package vn.softdreams.materialmatchingservice.benchmark;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.http.HttpHost;
import org.elasticsearch.client.RestClient;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.util.ReflectionTestUtils;
import vn.softdreams.materialmatchingservice.cdc.CdcNormalizerProperties;
import vn.softdreams.materialmatchingservice.query.AliasExpander;
import vn.softdreams.materialmatchingservice.query.AttributeExtractor;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;
import vn.softdreams.materialmatchingservice.query.QueryNormalizer;
import vn.softdreams.materialmatchingservice.query.QueryProcessor;
import vn.softdreams.materialmatchingservice.query.UnitNormalizer;
import vn.softdreams.materialmatchingservice.repository.MaterialAliasRepository;
import vn.softdreams.materialmatchingservice.retrieval.CandidateUnionService;
import vn.softdreams.materialmatchingservice.retrieval.ExactRetriever;
import vn.softdreams.materialmatchingservice.retrieval.FuzzyRetriever;
import vn.softdreams.materialmatchingservice.retrieval.TokenSetRetriever;
import vn.softdreams.materialmatchingservice.search.CdcSourceRegistry;
import vn.softdreams.materialmatchingservice.search.ElasticsearchMaterialStore;
import vn.softdreams.materialmatchingservice.search.EmbeddingProvider;
import vn.softdreams.materialmatchingservice.search.HybridMaterialCandidate;
import vn.softdreams.materialmatchingservice.search.HybridMaterialSearchService;
import vn.softdreams.materialmatchingservice.search.HybridSearchBranches;
import vn.softdreams.materialmatchingservice.search.MaterialAttributeValidator;
import vn.softdreams.materialmatchingservice.search.MaterialSearchHit;
import vn.softdreams.materialmatchingservice.search.MaterialSearchDocument;
import vn.softdreams.materialmatchingservice.search.MaterialSearchProperties;
import vn.softdreams.materialmatchingservice.search.MaterialSearchUnit;
import vn.softdreams.materialmatchingservice.search.MaterialSearchQuery;
import vn.softdreams.materialmatchingservice.search.RerankerClient;
import vn.softdreams.materialmatchingservice.search.TeiEmbeddingProvider;
import vn.softdreams.materialmatchingservice.search.TeiRerankerClient;

/**
 * Opt-in, read-only trace of the production hybrid pipeline against an EXISTING index (no indexing,
 * no writes): -Dtrace.queries=<json [{queryId, rawDescription, expectedMaterialGoodsIds?}]>
 * -Dtrace.output=<json> -Dtrace.companyId=<uuid> [-Dtrace.sourceId=eb99-gr2 -Dtrace.routingKey=200_2].
 * Uses the same defaults as application-dev.yml (attributes + reranker enabled).
 */
class LiveHybridTraceTest {
    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();

    @Test
    void traceLiveIndex() throws Exception {
        Assumptions.assumeTrue(System.getProperty("trace.queries") != null, "Live trace is opt-in");
        ((ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME))
            .setLevel(ch.qos.logback.classic.Level.WARN);
        Path queries = Paths.get(System.getProperty("trace.queries"));
        Path output = Paths.get(System.getProperty("trace.output", "target/live-trace.json"));
        UUID companyId = UUID.fromString(System.getProperty("trace.companyId"));
        String sourceId = System.getProperty("trace.sourceId", "eb99-gr2");
        String routingKey = System.getProperty("trace.routingKey", "200_2");

        MaterialSearchProperties properties = new MaterialSearchProperties();
        properties.setEnabled(true);
        properties.setEndpoint(System.getProperty("trace.esEndpoint", "http://localhost:9200"));
        properties.setReadAlias(System.getProperty("trace.readAlias", "material-goods-read-v1"));
        properties.setWriteAlias("material-goods-write-v1");
        properties.setPhysicalIndex("material-goods-v1-000002");
        String catalogPath = System.getProperty("trace.catalog");
        String suffix = Long.toString(System.currentTimeMillis());
        if (catalogPath != null) {
            properties.setPhysicalIndex("material-goods-trace-" + suffix);
            properties.setReadAlias("material-goods-trace-read-" + suffix);
            properties.setWriteAlias("material-goods-trace-write-" + suffix);
        }
        properties.getEmbedding().setEnabled(true);
        properties.getEmbedding().setProvider("tei");
        properties.getEmbedding().setEndpoint(System.getProperty("trace.teiEndpoint", "http://localhost:8093"));
        properties.getEmbedding().setModelId("intfloat/multilingual-e5-small@919cfbe11fbf4f1b9bb321007c46c14feaf84227");
        properties.getAttributes().setEnabled(Boolean.parseBoolean(System.getProperty("trace.attributes", "true")));
        properties.getReranker().setEnabled(Boolean.parseBoolean(System.getProperty("trace.reranker", "true")));
        properties.getReranker().setEndpoint(System.getProperty("trace.rerankerEndpoint", "http://localhost:8094"));
        BenchmarkTuning.apply(properties);

        RestClient client = RestClient.builder(HttpHost.create(properties.getEndpoint())).build();
        TeiEmbeddingProvider embeddings = new TeiEmbeddingProvider(properties, mapper, metrics);
        TeiRerankerClient reranker = properties.getReranker().isEnabled() ? new TeiRerankerClient(properties, mapper, metrics) : null;
        try {
            ElasticsearchMaterialStore store = new ElasticsearchMaterialStore(client, mapper, properties, metrics);
            if (catalogPath != null) {
                store.ensureInitialIndex();
                indexCatalog(mapper.readTree(Paths.get(catalogPath).toFile()), embeddings, store, sourceId, companyId);
                store.activateReadAlias();
            }
            QueryProcessor processor = queryProcessor();
            HybridMaterialSearchService search = searchService(properties, store, embeddings, reranker, sourceId, routingKey);
            JsonNode rows = mapper.readTree(queries.toFile());
            List<QueryFeatures> features = new ArrayList<>();
            for (JsonNode row : rows) { features.add(processor.process(row.path("rawDescription").asText(), companyId)); }

            List<float[]> vectors = embeddings.embedQueries(semanticTexts(features));
            List<MaterialSearchQuery> searchQueries = new ArrayList<>();
            for (int i = 0; i < features.size(); i++) {
                searchQueries.add(HybridMaterialSearchService.toSearchQuery(features.get(i), vectors.get(i)));
            }
            List<HybridSearchBranches> branches = store.search(sourceId, companyId.toString(), searchQueries);
            List<List<HybridMaterialCandidate>> results = search.search(companyId, routingKey, features);

            List<Map<String, Object>> out = new ArrayList<>();
            int labeled = 0; int correct = 0; int found = 0;
            for (int i = 0; i < features.size(); i++) {
                JsonNode row = rows.get(i); QueryFeatures f = features.get(i);
                Map<String, Object> value = new LinkedHashMap<>();
                value.put("queryId", row.path("queryId").asText());
                value.put("raw", f.getOriginalText());
                value.put("semanticText", f.getSemanticText());
                value.put("lexicalKey", f.getLexicalKey());
                value.put("retrievalText", f.getRetrievalText());
                value.put("tokens", f.getTokens());
                value.put("lexical", hits(branches.get(i).getLexical()));
                value.put("semantic", hits(branches.get(i).getSemantic()));
                List<Map<String, Object>> top = new ArrayList<>();
                for (HybridMaterialCandidate c : results.get(i)) {
                    Map<String, Object> t = new LinkedHashMap<>();
                    t.put("id", c.getDocument().getMaterialGoodsId());
                    t.put("code", c.getDocument().getMaterialGoodsCode());
                    t.put("name", c.getDocument().getMaterialGoodsName());
                    t.put("score", c.getScore()); t.put("rrf", c.getRrfScore()); t.put("exact", c.isExact());
                    t.put("lexicalScore", c.getLexicalScore()); t.put("semanticScore", c.getSemanticScore());
                    t.put("tie", c.getLexicalTieBreak()); t.put("attributePenalty", c.getAttributePenalty());
                    t.put("reranked", c.isReranked()); t.put("rerankerScore", c.getRerankerScore());
                    top.add(t);
                }
                value.put("top", top);
                List<String> expected = new ArrayList<>();
                row.path("expectedMaterialGoodsIds").forEach(node -> expected.add(node.asText()));
                if (!expected.isEmpty()) {
                    labeled++;
                    int rank = 0;
                    for (int j = 0; j < results.get(i).size(); j++) {
                        if (expected.contains(results.get(i).get(j).getDocument().getMaterialGoodsId())) { rank = j + 1; break; }
                    }
                    if (rank == 1) { correct++; }
                    if (rank > 0) { found++; }
                    value.put("expectedRank", rank);
                }
                out.add(value);
            }
            Map<String, Object> report = new LinkedHashMap<>();
            report.put("queries", features.size()); report.put("labeled", labeled);
            report.put("top1Correct", correct); report.put("top5Found", found);
            report.put("counters", counters());
            report.put("rows", out);
            if (output.getParent() != null) { Files.createDirectories(output.getParent()); }
            mapper.writeValue(output.toFile(), report);
            System.out.println("LIVE TRACE labeled=" + labeled + " top1=" + correct + " top5=" + found + " -> " + output.toAbsolutePath());
        } finally {
            if (catalogPath != null) {
                try { client.performRequest(new org.elasticsearch.client.Request("DELETE", "/" + properties.getPhysicalIndex())); } catch (Exception ignored) {}
            }
            if (reranker != null) { reranker.close(); }
            embeddings.close();
            client.close();
        }
    }

    /** Mirrors MaterialSearchAggregateRepository document construction (searchText/semanticText/normalized keys). */
    private void indexCatalog(JsonNode rows, TeiEmbeddingProvider embeddings, ElasticsearchMaterialStore store,
        String sourceId, UUID companyId) {
        QueryNormalizer normalizer = new QueryNormalizer();
        List<MaterialSearchDocument> documents = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        for (JsonNode row : rows) {
            MaterialSearchDocument document = new MaterialSearchDocument();
            document.setSourceId(sourceId); document.setDatabase("TRACE"); document.setCompanyId(companyId.toString());
            document.setMaterialGoodsId(row.path("id").asText());
            document.setDocumentId(MaterialSearchDocument.documentId(sourceId, companyId.toString(), document.getMaterialGoodsId()));
            document.setActive(true); document.setTombstone(false);
            document.setMaterialGoodsCode(row.path("materialGoodsCode").asText(""));
            document.setMaterialGoodsName(row.path("materialGoodsName").asText(""));
            String units = row.path("unitName").asText("");
            document.setNormalizedCode(normalizer.toLexicalKey(document.getMaterialGoodsCode()));
            document.setNormalizedName(normalizer.toLexicalKey(document.getMaterialGoodsName()));
            document.setSearchText(join(document.getMaterialGoodsCode(), document.getMaterialGoodsName(), units));
            document.setSemanticText(join(document.getMaterialGoodsName(), document.getMaterialGoodsCode(), units).toLowerCase(java.util.Locale.ROOT));
            List<MaterialSearchUnit> unitList = new ArrayList<>();
            for (String name : units.isEmpty() ? new String[0] : units.split(" ")) {
                MaterialSearchUnit unit = new MaterialSearchUnit(); unit.setUnitName(name); unit.setMainUnit(unitList.isEmpty()); unitList.add(unit);
            }
            document.setUnits(unitList);
            documents.add(document); texts.add(document.getSemanticText());
        }
        List<float[]> vectors = embeddings.embedPassages(texts);
        List<ElasticsearchMaterialStore.VersionedDocument> operations = new ArrayList<>();
        for (int i = 0; i < documents.size(); i++) {
            documents.get(i).setEmbedding(vectors.get(i)); documents.get(i).setEmbeddingModelId(embeddings.modelId());
            operations.add(new ElasticsearchMaterialStore.VersionedDocument(documents.get(i), 1L));
            if (operations.size() == 200 || i == documents.size() - 1) { store.bulkUpsert(operations); operations = new ArrayList<>(); }
        }
    }

    private static String join(String... values) {
        StringBuilder out = new StringBuilder();
        for (String value : values) {
            if (value == null || value.trim().isEmpty()) { continue; }
            if (out.length() > 0) { out.append(" | "); }
            out.append(value.trim());
        }
        return out.toString();
    }

    private List<String> semanticTexts(List<QueryFeatures> features) {
        List<String> texts = new ArrayList<>();
        for (QueryFeatures f : features) { texts.add(f.getSemanticText()); }
        return texts;
    }

    private List<Map<String, Object>> hits(List<MaterialSearchHit> hits) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (MaterialSearchHit hit : hits.subList(0, Math.min(8, hits.size()))) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("rank", hit.getRank()); v.put("score", hit.getScore());
            v.put("name", hit.getDocument().getMaterialGoodsName()); v.put("id", hit.getDocument().getMaterialGoodsId());
            out.add(v);
        }
        return out;
    }

    private Map<String, Double> counters() {
        Map<String, Double> out = new LinkedHashMap<>();
        for (Meter meter : metrics.getMeters()) {
            if (meter instanceof Counter) {
                out.put(meter.getId().getName() + meter.getId().getTags(), ((Counter) meter).count());
            }
        }
        return out;
    }

    private QueryProcessor queryProcessor() {
        MaterialAliasRepository repository = mock(MaterialAliasRepository.class);
        when(repository.findApplicableAliases(any(UUID.class))).thenReturn(Collections.emptyList());
        QueryProcessor processor = new QueryProcessor(); ReflectionTestUtils.setField(processor, "queryNormalizer", new QueryNormalizer());
        AliasExpander expander = new AliasExpander(); ReflectionTestUtils.setField(expander, "materialAliasRepository", repository);
        ReflectionTestUtils.setField(processor, "aliasExpander", expander); ReflectionTestUtils.setField(processor, "unitNormalizer", new UnitNormalizer());
        ReflectionTestUtils.setField(processor, "attributeExtractor", new AttributeExtractor());
        return processor;
    }

    private HybridMaterialSearchService searchService(MaterialSearchProperties properties, ElasticsearchMaterialStore store,
        EmbeddingProvider provider, RerankerClient reranker, String sourceId, String routingKey) {
        StaticListableBeanFactory factory = new StaticListableBeanFactory(); factory.addBean("embeddingProvider", provider);
        if (reranker != null) { factory.addBean("rerankerClient", reranker); }
        CdcNormalizerProperties normalizer = new CdcNormalizerProperties();
        CdcNormalizerProperties.Source source = new CdcNormalizerProperties.Source();
        source.setDatabase("EB99_GR2"); source.setRoutingKey(routingKey);
        normalizer.setSources(Collections.singletonMap(sourceId, source));
        CandidateUnionService union = new CandidateUnionService(); QueryNormalizer qn = new QueryNormalizer();
        ExactRetriever exact = new ExactRetriever(); TokenSetRetriever token = new TokenSetRetriever(); FuzzyRetriever fuzzy = new FuzzyRetriever();
        ReflectionTestUtils.setField(exact, "queryNormalizer", qn); ReflectionTestUtils.setField(token, "queryNormalizer", qn);
        ReflectionTestUtils.setField(fuzzy, "queryNormalizer", qn); ReflectionTestUtils.setField(union, "exactRetriever", exact);
        ReflectionTestUtils.setField(union, "tokenSetRetriever", token); ReflectionTestUtils.setField(union, "fuzzyRetriever", fuzzy);
        return new HybridMaterialSearchService(properties, new CdcSourceRegistry(normalizer), store,
            factory.getBeanProvider(EmbeddingProvider.class), factory.getBeanProvider(RerankerClient.class), union,
            new MaterialAttributeValidator(new AttributeExtractor(), properties), metrics);
    }
}
