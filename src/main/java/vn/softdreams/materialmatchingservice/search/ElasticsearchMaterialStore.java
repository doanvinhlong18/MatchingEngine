package vn.softdreams.materialmatchingservice.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.apache.http.HttpEntity;
import org.apache.http.entity.ContentType;
import org.apache.http.nio.entity.NStringEntity;
import org.apache.http.util.EntityUtils;
import org.elasticsearch.client.Request;
import org.elasticsearch.client.Response;
import org.elasticsearch.client.ResponseException;
import org.elasticsearch.client.RestClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import vn.softdreams.materialmatchingservice.query.QueryNormalizer;

@Component
@ConditionalOnProperty(prefix = "material-matching.search", name = "enabled", havingValue = "true")
public class ElasticsearchMaterialStore {
    private final RestClient client;
    private final ObjectMapper objectMapper;
    private final MaterialSearchProperties properties;
    private final MeterRegistry meterRegistry;

    public ElasticsearchMaterialStore(
        RestClient client,
        ObjectMapper objectMapper,
        MaterialSearchProperties properties,
        MeterRegistry meterRegistry
    ) {
        this.client = client;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.meterRegistry = meterRegistry;
    }

    public void ensureInitialIndex() {
        String index = properties.getPhysicalIndex();
        if (!exists("/" + index)) {
            Request create = new Request("PUT", "/" + index);
            create.setEntity(jsonEntity(readClasspath("search/material-goods-v1.json")));
            perform(create, "create_index");
        }
        ObjectNode aliases = objectMapper.createObjectNode();
        ArrayNode actions = aliases.putArray("actions");
        ObjectNode remove = actions.addObject().putObject("remove");
        remove.put("index", "*");
        remove.put("alias", properties.getWriteAlias());
        remove.put("must_exist", false);
        ObjectNode add = actions.addObject().putObject("add");
        add.put("index", index);
        add.put("alias", properties.getWriteAlias());
        add.put("is_write_index", true);
        Request alias = new Request("POST", "/_aliases");
        alias.setEntity(jsonEntity(aliases.toString()));
        perform(alias, "write_alias");
    }

    public boolean isReadAliasReady() {
        return exists("/_alias/" + properties.getReadAlias());
    }

    public void activateReadAlias() {
        ObjectNode requestBody = objectMapper.createObjectNode();
        ArrayNode actions = requestBody.putArray("actions");
        ObjectNode remove = actions.addObject().putObject("remove");
        remove.put("index", "*");
        remove.put("alias", properties.getReadAlias());
        remove.put("must_exist", false);
        ObjectNode add = actions.addObject().putObject("add");
        add.put("index", properties.getPhysicalIndex());
        add.put("alias", properties.getReadAlias());
        Request request = new Request("POST", "/_aliases");
        request.setEntity(jsonEntity(requestBody.toString()));
        perform(request, "read_alias");
    }

    public BulkResult bulkUpsert(List<VersionedDocument> operations) {
        if (operations == null || operations.isEmpty()) { return new BulkResult(0, 0); }
        StringBuilder body = new StringBuilder();
        for (VersionedDocument operation : operations) {
            MaterialSearchDocument document = operation.getDocument();
            ObjectNode metadata = objectMapper.createObjectNode();
            ObjectNode index = metadata.putObject("index");
            index.put("_index", properties.getWriteAlias());
            index.put("_id", document.getDocumentId());
            index.put("routing", document.routing());
            index.put("version", operation.getVersion());
            index.put("version_type", "external_gte");
            body.append(metadata).append('\n');
            try {
                body.append(objectMapper.writer().without(SerializationFeature.INDENT_OUTPUT).writeValueAsString(document)).append('\n');
            }
            catch (IOException e) { throw new IllegalArgumentException("Unable to serialize search document", e); }
        }
        Request request = new Request("POST", "/_bulk");
        request.setEntity(new NStringEntity(body.toString(), ContentType.create("application/x-ndjson", StandardCharsets.UTF_8)));
        JsonNode response = parse(perform(request, "bulk"));
        int indexed = 0;
        int stale = 0;
        for (JsonNode item : response.path("items")) {
            JsonNode result = item.path("index");
            int status = result.path("status").asInt();
            if (status >= 200 && status < 300) { indexed++; continue; }
            String type = result.path("error").path("type").asText();
            if (status == 409 && "version_conflict_engine_exception".equals(type)) { stale++; continue; }
            throw new ElasticsearchOperationException(
                "Elasticsearch bulk item failed status=" + status + " type=" + type,
                status
            );
        }
        meterRegistry.counter("material_matching.search.indexed", "outcome", "upsert").increment(indexed);
        meterRegistry.counter("material_matching.search.indexed", "outcome", "stale").increment(stale);
        return new BulkResult(indexed, stale);
    }

    public List<HybridSearchBranches> search(
        String sourceId,
        String companyId,
        List<MaterialSearchQuery> queries
    ) {
        if (queries == null || queries.isEmpty()) { return Collections.emptyList(); }
        String routing = sourceId + "|" + companyId;
        StringBuilder ndjson = new StringBuilder();
        List<Boolean> hasVector = new ArrayList<>();
        for (MaterialSearchQuery query : queries) {
            ndjson.append(searchHeader(routing)).append('\n');
            ndjson.append(lexicalBody(sourceId, companyId, query)).append('\n');
            boolean vector = query.getEmbedding() != null;
            hasVector.add(vector);
            if (vector) {
                ndjson.append(searchHeader(routing)).append('\n');
                ndjson.append(vectorBody(sourceId, companyId, query)).append('\n');
            }
        }
        Request request = new Request("POST", "/_msearch");
        request.setEntity(new NStringEntity(ndjson.toString(), ContentType.create("application/x-ndjson", StandardCharsets.UTF_8)));
        JsonNode responses = parse(perform(request, "msearch")).path("responses");
        List<HybridSearchBranches> result = new ArrayList<>(queries.size());
        int cursor = 0;
        for (boolean vector : hasVector) {
            JsonNode lexicalResponse = responses.path(cursor++);
            if (lexicalResponse.has("error")) {
                throw new ElasticsearchOperationException("Lexical search failed: " + lexicalResponse.path("error").path("type").asText(), 500);
            }
            List<MaterialSearchHit> lexical = hits(lexicalResponse);
            List<MaterialSearchHit> semantic = Collections.emptyList();
            boolean semanticAvailable = false;
            if (vector) {
                JsonNode vectorResponse = responses.path(cursor++);
                if (!vectorResponse.has("error")) {
                    semantic = hits(vectorResponse);
                    semanticAvailable = vectorResponse.path("hits").path("hits").isArray() &&
                        !vectorResponse.path("timed_out").asBoolean() && vectorResponse.path("_shards").path("failed").asInt() == 0;
                } else {
                    meterRegistry.counter("material_matching.search.fallback", "reason", "vector_response_error").increment();
                }
            }
            result.add(new HybridSearchBranches(lexical, semantic, semanticAvailable));
        }
        return result;
    }

    public long countActive() {
        ObjectNode body = objectMapper.createObjectNode();
        body.putObject("query").putObject("term").putObject("isActive").put("value", true);
        Request request = new Request("POST", "/" + properties.getPhysicalIndex() + "/_count");
        request.setEntity(jsonEntity(body.toString()));
        return parse(perform(request, "count")).path("count").asLong();
    }

    public long countActive(String sourceId) {
        ObjectNode body = objectMapper.createObjectNode();
        ObjectNode bool = body.putObject("query").putObject("bool");
        ArrayNode filters = bool.putArray("filter");
        filters.addObject().putObject("term").putObject("isActive").put("value", true);
        filters.addObject().putObject("term").putObject("sourceId").put("value", sourceId);
        Request request = new Request("POST", "/" + properties.getPhysicalIndex() + "/_count");
        request.setEntity(jsonEntity(body.toString()));
        return parse(perform(request, "count_source")).path("count").asLong();
    }

    private String searchHeader(String routing) {
        ObjectNode header = objectMapper.createObjectNode();
        header.put("index", properties.getReadAlias());
        header.put("routing", routing);
        return header.toString();
    }

    public void refresh() {
        perform(new Request("POST", "/" + properties.getPhysicalIndex() + "/_refresh"), "refresh");
    }

    public long countActive(String sourceId, String companyId) {
        ObjectNode body = objectMapper.createObjectNode();
        addTenantFilter(body.putObject("query").putObject("bool").putArray("filter"), sourceId, companyId);
        Request request = new Request("POST", "/" + properties.getPhysicalIndex() + "/_count");
        request.setEntity(jsonEntity(body.toString()));
        return parse(perform(request, "count_tenant")).path("count").asLong();
    }

    /** Count full literal code/name collisions across the tenant, not just the retrieved top-K. */
    public List<String> uniqueExactCandidates(String sourceId, String companyId, List<MaterialSearchDocument> candidates) {
        if (candidates.isEmpty()) { return Collections.emptyList(); }
        StringBuilder payload = new StringBuilder();
        for (MaterialSearchDocument candidate : candidates) {
            ObjectNode body = commonSearchBody(2);
            body.put("track_total_hits", true);
            body.putArray("_source").add("materialGoodsId");
            ObjectNode bool = body.putObject("query").putObject("bool");
            addTenantFilter(bool.putArray("filter"), sourceId, companyId);
            ArrayNode should = bool.putArray("should");
            for (String literal : new String[] {candidate.getMaterialGoodsCode(), candidate.getMaterialGoodsName()}) {
                if (literal == null || literal.isEmpty()) { continue; }
                // Include cross-field collisions (a name can also be another material's code),
                // and normalized equivalents so NFC/spacing/known old "đ" keys cannot hide a duplicate.
                for (String field : new String[] {"materialGoodsCode", "materialGoodsName.raw"}) {
                    should.addObject().putObject("term").put(field, literal);
                }
                QueryNormalizer normalizer = new QueryNormalizer();
                Set<String> keys = new LinkedHashSet<>();
                keys.add(normalizer.toLexicalKey(literal));
                keys.add(normalizer.toLexicalKey(Normalizer.normalize(literal, Normalizer.Form.NFC)
                    .replace("đ", "").replace("Đ", "")));
                for (String key : keys) {
                    if (key.isEmpty()) { continue; }
                    for (String field : new String[] {"normalizedCode", "normalizedName"}) {
                        should.addObject().putObject("term").put(field, key);
                    }
                }
            }
            bool.put("minimum_should_match", 1);
            payload.append(searchHeader(sourceId + "|" + companyId)).append('\n').append(body).append('\n');
        }
        Request request = new Request("POST", "/_msearch");
        request.setEntity(new NStringEntity(payload.toString(), ContentType.create("application/x-ndjson", StandardCharsets.UTF_8)));
        JsonNode responses = parse(perform(request, "exact_uniqueness")).path("responses");
        List<String> unique = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            JsonNode row = responses.path(i);
            JsonNode total = row.path("hits").path("total");
            JsonNode hits = row.path("hits").path("hits");
            boolean verified = !row.has("error") && !row.path("timed_out").asBoolean() &&
                row.path("_shards").path("failed").asInt() == 0 && "eq".equals(total.path("relation").asText()) &&
                total.path("value").asLong(-1) == 1 && hits.size() == 1;
            String id = verified ? hits.path(0).path("_source").path("materialGoodsId").asText() : null;
            unique.add(candidates.get(i).getMaterialGoodsId().equals(id) ? id : null);
        }
        return unique;
    }

    private String lexicalBody(String sourceId, String companyId, MaterialSearchQuery query) {
        ObjectNode body = commonSearchBody(properties.getLexicalCandidates());
        ObjectNode bool = body.putObject("query").putObject("bool");
        addTenantFilter(bool.putArray("filter"), sourceId, companyId);
        ArrayNode should = bool.putArray("should");
        termBoost(should, "normalizedCode", query.getLexicalKey(), 100d);
        termBoost(should, "normalizedName", query.getLexicalKey(), 80d);
        if (properties.getAdaptive().isModelCodeRetrievalEnabled()) {
            QueryNormalizer normalizer = new QueryNormalizer();
            for (String model : query.getModelCodes()) {
                // Codes must be literal; fuzzy matching CPR6EA against CPR8EA is unsafe.
                termBoost(should, "normalizedCode", normalizer.toLexicalKey(model), 100d);
                matchPhrase(should, "materialGoodsName", model, 80d);
                matchPhrase(should, "searchText", model, 40d);
            }
        }
        ObjectNode multi = should.addObject().putObject("multi_match");
        multi.put("query", query.getText());
        multi.putArray("fields").add("materialGoodsCode^8").add("materialGoodsName^4").add("searchText^2");
        multi.put("type", "best_fields");
        multi.put("fuzziness", "AUTO");
        multi.put("prefix_length", 1);
        if (properties.getLexicalCoverageBoost() > 0d) {
            // Reward names that contain most query terms: BM25 alone lets a short name sharing one rare
            // term ("LÁ CHANH", "Béc cắt số 0") tie or beat names that contain the whole phrase ("Thuốc lá ...").
            ObjectNode coverage = should.addObject().putObject("match").putObject("materialGoodsName");
            coverage.put("query", query.getText());
            coverage.put("minimum_should_match", "2<75%");
            coverage.put("boost", properties.getLexicalCoverageBoost());
        }
        addVietnameseClauses(should, query);
        bool.put("minimum_should_match", 1);
        return body.toString();
    }

    /**
     * Cac menh de chi cong diem (khong loc) dua tren subfield cua materialGoodsName:
     * - vi: am tiet dung dau ("rọi" != "rối", "hủ" != "hũ") - asciifolding cu coi chung la mot.
     * - vi_bigram/bigram: tu ghep 2 am tiet ("ba rọi", "đậu hủ"); dung dau duoc tron diem, khong dau mot nua.
     * - head: tu ghep dau tien cua mo ta (tu chinh) nam trong ten; dung dau tron diem, khong dau mot nua.
     * Tren index cu chua co subfield, cac menh de nay khong khop gi (diem 0) nen van tuong thich nguoc.
     */
    private void addVietnameseClauses(ArrayNode should, MaterialSearchQuery query) {
        String accented = query.getAccentedText();
        if (accented != null && !accented.trim().isEmpty()) {
            if (properties.getLexicalAccentBoost() > 0d) {
                match(should, "materialGoodsName.vi", accented, properties.getLexicalAccentBoost());
            }
            if (properties.getLexicalBigramBoost() > 0d) {
                match(should, "materialGoodsName.vi_bigram", accented, properties.getLexicalBigramBoost() / 2d);
                match(should, "materialGoodsName.bigram", accented, properties.getLexicalBigramBoost() / 2d);
            }
        }
        String head = query.getHeadPhrase();
        if (head != null && !head.trim().isEmpty() && properties.getLexicalHeadBoost() > 0d) {
            matchPhrase(should, "materialGoodsName.vi", head, properties.getLexicalHeadBoost() / 2d);
            matchPhrase(should, "materialGoodsName", head, properties.getLexicalHeadBoost() / 2d);
        }
    }

    private static void match(ArrayNode should, String field, String text, double boost) {
        ObjectNode clause = should.addObject().putObject("match").putObject(field);
        clause.put("query", text);
        clause.put("boost", boost);
    }

    private static void matchPhrase(ArrayNode should, String field, String text, double boost) {
        ObjectNode clause = should.addObject().putObject("match_phrase").putObject(field);
        clause.put("query", text);
        clause.put("boost", boost);
    }

    private String vectorBody(String sourceId, String companyId, MaterialSearchQuery query) {
        ObjectNode body = commonSearchBody(properties.getVectorCandidates());
        ObjectNode knn = body.putObject("knn");
        knn.put("field", "embedding");
        ArrayNode vector = knn.putArray("query_vector");
        for (float value : query.getEmbedding()) { vector.add(value); }
        knn.put("k", properties.getVectorCandidates());
        knn.put("num_candidates", properties.getKnnNumCandidates());
        ObjectNode filter = knn.putObject("filter").putObject("bool");
        addTenantFilter(filter.putArray("filter"), sourceId, companyId);
        return body.toString();
    }

    private ObjectNode commonSearchBody(int size) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("size", size);
        body.putObject("_source").putArray("excludes").add("embedding");
        return body;
    }

    private void addTenantFilter(ArrayNode filters, String sourceId, String companyId) {
        filters.addObject().putObject("term").putObject("sourceId").put("value", sourceId);
        filters.addObject().putObject("term").putObject("companyId").put("value", companyId);
        filters.addObject().putObject("term").putObject("isActive").put("value", true);
    }

    private void termBoost(ArrayNode should, String field, String value, double boost) {
        ObjectNode term = should.addObject().putObject("term").putObject(field);
        term.put("value", value == null ? "" : value);
        term.put("boost", boost);
    }

    private List<MaterialSearchHit> hits(JsonNode response) {
        List<MaterialSearchHit> result = new ArrayList<>();
        int rank = 1;
        for (JsonNode hit : response.path("hits").path("hits")) {
            MaterialSearchDocument document = objectMapper.convertValue(hit.path("_source"), MaterialSearchDocument.class);
            result.add(new MaterialSearchHit(document, rank++, hit.path("_score").asDouble()));
        }
        return result;
    }

    private boolean exists(String endpoint) {
        Request request = new Request("HEAD", endpoint);
        try {
            Response response = client.performRequest(request);
            int status = response.getStatusLine().getStatusCode();
            return status >= 200 && status < 300;
        }
        catch (ResponseException e) {
            if (e.getResponse().getStatusLine().getStatusCode() == 404) { return false; }
            throw translate("Elasticsearch HEAD " + endpoint + " failed", e);
        } catch (IOException e) { throw new ElasticsearchOperationException("Elasticsearch HEAD " + endpoint + " failed", 0, e); }
    }

    private Response perform(Request request, String operation) {
        long started = System.nanoTime();
        try {
            Response response = client.performRequest(request);
            meterRegistry.counter("material_matching.search.elasticsearch", "operation", operation, "outcome", "success").increment();
            return response;
        } catch (ResponseException e) {
            meterRegistry.counter("material_matching.search.elasticsearch", "operation", operation, "outcome", "failure").increment();
            throw translate("Elasticsearch " + operation + " failed", e);
        } catch (IOException e) {
            meterRegistry.counter("material_matching.search.elasticsearch", "operation", operation, "outcome", "failure").increment();
            throw new ElasticsearchOperationException("Elasticsearch " + operation + " failed", 0, e);
        } finally {
            meterRegistry.timer("material_matching.search.elasticsearch_latency", "operation", operation)
                .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
        }
    }

    private ElasticsearchOperationException translate(String message, ResponseException e) {
        return new ElasticsearchOperationException(message, e.getResponse().getStatusLine().getStatusCode(), e);
    }

    private JsonNode parse(Response response) {
        try {
            HttpEntity entity = response.getEntity();
            return entity == null ? objectMapper.createObjectNode() : objectMapper.readTree(EntityUtils.toByteArray(entity));
        } catch (IOException e) { throw new ElasticsearchOperationException("Unable to parse Elasticsearch response", 0, e); }
    }

    private String readClasspath(String path) {
        try (InputStream input = new ClassPathResource(path).getInputStream()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) { throw new IllegalStateException("Missing classpath resource " + path, e); }
    }

    private NStringEntity jsonEntity(String body) { return new NStringEntity(body, ContentType.APPLICATION_JSON); }

    public static class VersionedDocument {
        private final MaterialSearchDocument document;
        private final long version;
        public VersionedDocument(MaterialSearchDocument document, long version) {
            if (version <= 0) { throw new IllegalArgumentException("Elasticsearch external version must be positive"); }
            this.document = document;
            this.version = version;
        }
        public MaterialSearchDocument getDocument() { return document; }
        public long getVersion() { return version; }
    }

    public static class BulkResult {
        private final int indexed;
        private final int stale;
        BulkResult(int indexed, int stale) { this.indexed = indexed; this.stale = stale; }
        public int getIndexed() { return indexed; }
        public int getStale() { return stale; }
    }
}
