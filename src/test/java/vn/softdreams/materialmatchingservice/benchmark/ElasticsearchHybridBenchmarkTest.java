package vn.softdreams.materialmatchingservice.benchmark;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.apache.http.HttpHost;
import org.elasticsearch.client.Request;
import org.elasticsearch.client.RestClient;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.util.ReflectionTestUtils;
import vn.softdreams.materialmatchingservice.cdc.CdcNormalizerProperties;
import vn.softdreams.materialmatchingservice.domain.MaterialAlias;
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
import vn.softdreams.materialmatchingservice.search.LocalOnnxEmbeddingProvider;
import vn.softdreams.materialmatchingservice.search.MaterialSearchDocument;
import vn.softdreams.materialmatchingservice.search.MaterialSearchProperties;
import vn.softdreams.materialmatchingservice.search.MaterialSearchUnit;

class ElasticsearchHybridBenchmarkTest {
    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();

    @Test
    void evaluatePinnedOnnxBm25KnnRrfAgainstHeldOutTestSplit() throws Exception {
        Assumptions.assumeTrue(has("hybrid.catalog") && has("hybrid.queries") && has("hybrid.aliases") &&
            has("hybrid.output") && has("hybrid.summary") && has("hybrid.modelDir"), "Hybrid benchmark is opt-in");
        Path catalog = path("hybrid.catalog"); Path queries = path("hybrid.queries"); Path aliases = path("hybrid.aliases");
        Path output = output("hybrid.output"); Path summaryOutput = output("hybrid.summary");
        String endpoint = System.getProperty("hybrid.endpoint", "http://localhost:9200");
        String suffix = Long.toString(System.currentTimeMillis());
        MaterialSearchProperties properties = properties(endpoint, suffix);
        RestClient client = RestClient.builder(HttpHost.create(endpoint)).build();
        LocalOnnxEmbeddingProvider embeddings = new LocalOnnxEmbeddingProvider(properties, metrics);
        ElasticsearchMaterialStore store = new ElasticsearchMaterialStore(client, mapper, properties, metrics);
        try {
            store.ensureInitialIndex();
            JsonNode catalogRows = mapper.readTree(catalog.toFile());
            indexCatalog(catalogRows, embeddings, store);
            store.activateReadAlias();
            List<MaterialAlias> aliasRows = readAliases(aliases);
            QueryProcessor processor = queryProcessor(aliasRows);
            HybridMaterialSearchService search = searchService(properties, store, embeddings);
            JsonNode queryRows = mapper.readTree(queries.toFile());
            List<QueryFeatures> features = new ArrayList<>();
            for (JsonNode query : queryRows) { features.add(processor.process(required(query, "rawDescription"), companyId())); }

            search.search(companyId(), "benchmark", Collections.singletonList(features.get(0)));
            long batchStarted = System.nanoTime();
            List<List<HybridMaterialCandidate>> results = search.search(companyId(), "benchmark", features);
            long batchMs = (System.nanoTime() - batchStarted) / 1_000_000L;
            List<Long> singleLatencies = new ArrayList<>();
            for (QueryFeatures feature : features) {
                long started = System.nanoTime();
                search.search(companyId(), "benchmark", Collections.singletonList(feature));
                singleLatencies.add((System.nanoTime() - started) / 1_000_000L);
            }
            Report report = report(queryRows, features, results, catalogRows.size(), aliasRows.size(), batchMs, singleLatencies);
            write(output, report.payload);
            write(summaryOutput, report.summary);
            if (Boolean.parseBoolean(System.getProperty("hybrid.enforceGate", "false"))) {
                assertThat(report.gatePassed).as("hybrid quality gate; inspect " + summaryOutput).isTrue();
            }
        } finally {
            try { client.performRequest(new Request("DELETE", "/" + properties.getPhysicalIndex())); } catch (Exception ignored) {}
            embeddings.close(); client.close();
        }
    }

    private void indexCatalog(JsonNode rows, EmbeddingProvider embeddings, ElasticsearchMaterialStore store) {
        QueryNormalizer normalizer = new QueryNormalizer();
        List<MaterialSearchDocument> documents = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        for (JsonNode row : rows) {
            MaterialSearchDocument document = new MaterialSearchDocument();
            document.setSourceId("benchmark"); document.setDatabase("BENCHMARK"); document.setCompanyId(companyId().toString());
            document.setMaterialGoodsId(required(row, "id"));
            document.setDocumentId(MaterialSearchDocument.documentId("benchmark", companyId().toString(), document.getMaterialGoodsId()));
            document.setActive(row.path("active").asBoolean(true)); document.setTombstone(false);
            document.setMaterialGoodsCode(required(row, "materialGoodsCode"));
            document.setMaterialGoodsName(required(row, "materialGoodsName"));
            document.setNormalizedCode(normalizer.toLexicalKey(document.getMaterialGoodsCode()));
            document.setNormalizedName(normalizer.toLexicalKey(document.getMaterialGoodsName()));
            String unitName = row.path("unitName").asText("");
            document.setSearchText(document.getMaterialGoodsCode() + " | " + document.getMaterialGoodsName() + " | " + unitName);
            document.setSemanticText(document.getMaterialGoodsName() + " | " + document.getMaterialGoodsCode() + " | " + unitName);
            if (!unitName.isEmpty()) { MaterialSearchUnit unit = new MaterialSearchUnit(); unit.setUnitName(unitName); unit.setMainUnit(true); document.setUnits(Collections.singletonList(unit)); }
            documents.add(document); texts.add(document.getSemanticText());
        }
        List<float[]> vectors = embeddings.embedPassages(texts);
        List<ElasticsearchMaterialStore.VersionedDocument> operations = new ArrayList<>();
        for (int i = 0; i < documents.size(); i++) {
            documents.get(i).setEmbedding(vectors.get(i)); documents.get(i).setEmbeddingModelId(embeddings.modelId());
            operations.add(new ElasticsearchMaterialStore.VersionedDocument(documents.get(i), 1L));
            if (operations.size() == 100 || i == documents.size() - 1) { store.bulkUpsert(operations); operations = new ArrayList<>(); }
        }
    }

    private Report report(JsonNode queries, List<QueryFeatures> features, List<List<HybridMaterialCandidate>> results,
        int catalogSize, int aliasCount, long batchMs, List<Long> latencies) {
        int correct1 = 0; int found5 = 0; int exactRegression = 0;
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < queries.size(); i++) {
            JsonNode query = queries.get(i); String expected = required(query, "expectedMaterialGoodsId");
            int rank = 0;
            for (int j = 0; j < results.get(i).size(); j++) {
                if (expected.equals(results.get(i).get(j).getDocument().getMaterialGoodsId())) { rank = j + 1; break; }
            }
            if (rank == 1) { correct1++; } if (rank > 0) { found5++; }
            boolean exact = features.get(i).getLexicalKey().equalsIgnoreCase(new QueryNormalizer().toLexicalKey(query.path("expectedMaterialGoodsCode").asText(""))) ||
                features.get(i).getLexicalKey().equalsIgnoreCase(new QueryNormalizer().toLexicalKey(query.path("expectedMaterialGoodsName").asText("")));
            if (exact && rank != 1) { exactRegression++; }
            Map<String, Object> row = new LinkedHashMap<>(); row.put("queryId", required(query, "queryId"));
            row.put("rawDescription", required(query, "rawDescription")); row.put("expectedMaterialGoodsId", expected);
            row.put("expectedRank", rank == 0 ? null : rank); row.put("correctAt1", rank == 1);
            List<Map<String, Object>> candidates = new ArrayList<>();
            for (int j = 0; j < results.get(i).size(); j++) {
                HybridMaterialCandidate candidate = results.get(i).get(j); Map<String, Object> value = new LinkedHashMap<>();
                value.put("rank", j + 1); value.put("materialGoodsId", candidate.getDocument().getMaterialGoodsId());
                value.put("materialGoodsCode", candidate.getDocument().getMaterialGoodsCode()); value.put("score", candidate.getScore());
                value.put("exact", candidate.isExact()); candidates.add(value);
            }
            row.put("topCandidates", candidates); rows.add(row);
        }
        latencies.sort(Comparator.naturalOrder());
        long p95 = latencies.get(Math.max(0, (int) Math.ceil(latencies.size() * 0.95d) - 1));
        double accuracy = percent(correct1, queries.size()); double recall = percent(found5, queries.size());
        boolean gate = accuracy >= 94.77d && recall >= 98.69d && exactRegression == 0 && p95 <= 500L && batchMs <= 10_000L;
        Map<String, Object> summary = new LinkedHashMap<>(); summary.put("mode", "ELASTICSEARCH_HYBRID_LOCAL_ONNX");
        summary.put("catalogSize", catalogSize); summary.put("queryCount", queries.size()); summary.put("aliasCount", aliasCount);
        summary.put("accuracyAt1Pct", accuracy); summary.put("recallAt5Pct", recall); summary.put("exactRegressionCount", exactRegression);
        summary.put("singleQueryWarmedP95Ms", p95); summary.put("batchElapsedMs", batchMs); summary.put("qualityGatePassed", gate);
        summary.put("thresholds", Map.of("accuracyAt1Pct", 94.77d, "recallAt5Pct", 98.69d, "singleQueryWarmedP95Ms", 500, "batchElapsedMs", 10000));
        Map<String, Object> payload = new LinkedHashMap<>(); payload.put("summary", summary); payload.put("results", rows);
        return new Report(payload, summary, gate);
    }

    private HybridMaterialSearchService searchService(MaterialSearchProperties properties, ElasticsearchMaterialStore store,
        EmbeddingProvider provider) {
        StaticListableBeanFactory factory = new StaticListableBeanFactory(); factory.addBean("embeddingProvider", provider);
        return new HybridMaterialSearchService(properties, registry(), store, factory.getBeanProvider(EmbeddingProvider.class),
            candidateUnion(), metrics);
    }

    private CdcSourceRegistry registry() {
        CdcNormalizerProperties normalizer = new CdcNormalizerProperties(); CdcNormalizerProperties.Source source = new CdcNormalizerProperties.Source();
        source.setDatabase("BENCHMARK"); source.setRoutingKey("benchmark"); normalizer.setSources(Collections.singletonMap("benchmark", source));
        return new CdcSourceRegistry(normalizer);
    }

    private QueryProcessor queryProcessor(List<MaterialAlias> aliases) {
        MaterialAliasRepository repository = mock(MaterialAliasRepository.class); when(repository.findApplicableAliases(any(UUID.class))).thenReturn(aliases);
        QueryProcessor processor = new QueryProcessor(); ReflectionTestUtils.setField(processor, "queryNormalizer", new QueryNormalizer());
        AliasExpander expander = new AliasExpander(); ReflectionTestUtils.setField(expander, "materialAliasRepository", repository);
        ReflectionTestUtils.setField(processor, "aliasExpander", expander); ReflectionTestUtils.setField(processor, "unitNormalizer", new UnitNormalizer());
        ReflectionTestUtils.setField(processor, "attributeExtractor", new AttributeExtractor()); return processor;
    }

    private CandidateUnionService candidateUnion() {
        CandidateUnionService union = new CandidateUnionService(); QueryNormalizer normalizer = new QueryNormalizer();
        ExactRetriever exact = new ExactRetriever(); TokenSetRetriever token = new TokenSetRetriever(); FuzzyRetriever fuzzy = new FuzzyRetriever();
        ReflectionTestUtils.setField(exact, "queryNormalizer", normalizer); ReflectionTestUtils.setField(token, "queryNormalizer", normalizer);
        ReflectionTestUtils.setField(fuzzy, "queryNormalizer", normalizer); ReflectionTestUtils.setField(union, "exactRetriever", exact);
        ReflectionTestUtils.setField(union, "tokenSetRetriever", token); ReflectionTestUtils.setField(union, "fuzzyRetriever", fuzzy); return union;
    }

    private List<MaterialAlias> readAliases(Path path) throws Exception {
        List<MaterialAlias> result = new ArrayList<>(); for (JsonNode row : mapper.readTree(path.toFile())) {
            MaterialAlias alias = new MaterialAlias(); alias.setId(UUID.fromString(required(row, "id"))); alias.setAlias(required(row, "alias"));
            alias.setCanonicalValue(required(row, "canonicalValue")); alias.setSource(row.path("source").asText("BENCHMARK"));
            alias.setCreatedDate(LocalDateTime.now()); result.add(alias);
        } return result;
    }

    private MaterialSearchProperties properties(String endpoint, String suffix) {
        MaterialSearchProperties value = new MaterialSearchProperties(); value.setEnabled(true); value.setEndpoint(endpoint);
        value.setPhysicalIndex("material-goods-benchmark-" + suffix); value.setWriteAlias("material-goods-benchmark-write-" + suffix);
        value.setReadAlias("material-goods-benchmark-read-" + suffix); value.getEmbedding().setEnabled(true);
        value.getEmbedding().setModelDirectory(System.getProperty("hybrid.modelDir")); return value;
    }

    private Path path(String name) { Path value = Paths.get(System.getProperty(name)).toAbsolutePath().normalize(); if (!Files.isRegularFile(value)) { throw new IllegalArgumentException(name + " not found: " + value); } return value; }
    private Path output(String name) { return Paths.get(System.getProperty(name)).toAbsolutePath().normalize(); }
    private void write(Path path, Object value) throws Exception { if (path.getParent() != null) { Files.createDirectories(path.getParent()); } mapper.writeValue(path.toFile(), value); }
    private boolean has(String name) { return System.getProperty(name) != null && !System.getProperty(name).trim().isEmpty(); }
    private String required(JsonNode row, String field) { String value = row.path(field).asText(null); if (value == null || value.isEmpty()) { throw new IllegalArgumentException("Missing " + field); } return value; }
    private UUID companyId() { return UUID.fromString("00000000-0000-0000-0000-000000000001"); }
    private double percent(int value, int total) { return Math.round(10000d * value / total) / 100d; }

    private static class Report {
        final Map<String, Object> payload; final Map<String, Object> summary; final boolean gatePassed;
        Report(Map<String, Object> payload, Map<String, Object> summary, boolean gatePassed) { this.payload = payload; this.summary = summary; this.gatePassed = gatePassed; }
    }
}
