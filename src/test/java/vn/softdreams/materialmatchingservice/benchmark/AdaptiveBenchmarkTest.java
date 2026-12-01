package vn.softdreams.materialmatchingservice.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.http.HttpHost;
import org.elasticsearch.client.Request;
import org.elasticsearch.client.RestClient;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import vn.softdreams.materialmatchingservice.query.AttributeExtractor;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;
import vn.softdreams.materialmatchingservice.query.QueryProcessor;
import vn.softdreams.materialmatchingservice.search.*;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Opt-in, isolated synthetic catalog: real E5, Elasticsearch and Python model, no business DB. */
class AdaptiveBenchmarkTest {
    @Test
    void compareBaselineAndAdaptiveOnSameCatalogAndQueries() throws Exception {
        Assumptions.assumeTrue(Boolean.getBoolean("adaptive.benchmark"), "Adaptive integration benchmark is opt-in");
        ((ch.qos.logback.classic.Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME))
            .setLevel(ch.qos.logback.classic.Level.WARN);
        ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        String split = System.getProperty("adaptive.split", "dev");
        if (!List.of("dev", "test").contains(split)) { throw new IllegalArgumentException("Expected dev or test split"); }
        Path dataset = Paths.get("benchmark", "datasets", "v1");
        ArrayNode queries = (ArrayNode) mapper.readTree(dataset.resolve("queries-" + split + ".json").toFile());
        int limit = Integer.getInteger("adaptive.limit", queries.size());
        if (limit < 1) { throw new IllegalArgumentException("Positive benchmark limit required"); }
        while (queries.size() > limit) { queries.remove(queries.size() - 1); }
        if (Boolean.getBoolean("adaptive.includeNone")) {
            for (int i = 0; i < 8; i++) {
                queries.addObject().put("queryId", "fabricated-none-" + i)
                    .put("rawDescription", "fabricated interstellar component ZXQ" + (90000 + i))
                    .putNull("expectedMaterialGoodsId");
            }
        }
        ElasticsearchHybridBenchmarkTest fixture = new ElasticsearchHybridBenchmarkTest();
        MaterialSearchProperties properties = fixture.properties(System.getProperty("adaptive.esEndpoint", "http://localhost:9200"),
            "adaptive-" + System.currentTimeMillis());
        if (!properties.getPhysicalIndex().startsWith("material-goods-benchmark-adaptive-")) {
            throw new IllegalArgumentException("Benchmark requires isolated index");
        }
        properties.getEmbedding().setEndpoint(System.getProperty("adaptive.teiEndpoint", "http://localhost:8093"));
        properties.getAttributes().setEnabled(true); properties.getReranker().setEnabled(false);
        properties.getJointMatcher().setEnabled(true);
        properties.getJointMatcher().setEndpoint(System.getProperty("adaptive.jointEndpoint", "http://127.0.0.1:8095"));
        properties.getJointMatcher().setRequestTimeout(java.time.Duration.ofSeconds(30));
        properties.getAdaptive().setGatePolicyFile(System.getProperty("adaptive.gatePolicy"));
        properties.getAdaptive().setMinimumSelectProbability(Double.parseDouble(System.getProperty("adaptive.minimumSelectProbability", "0")));
        properties.getAdaptive().setMinimumSelectMargin(Double.parseDouble(System.getProperty("adaptive.minimumSelectMargin", "0")));
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        try (RestClient es = RestClient.builder(HttpHost.create(properties.getEndpoint())).build()) {
            ElasticsearchMaterialStore store = new ElasticsearchMaterialStore(es, mapper, properties, meters);
            EmbeddingProvider embeddings = fixture.embeddingProvider("tei", properties);
            // The legacy harness applies hybrid.teiEndpoint; restore this benchmark's explicit endpoint first.
            if (!System.getProperty("adaptive.teiEndpoint", "http://localhost:8093").equals(properties.getEmbedding().getEndpoint())) {
                throw new IllegalArgumentException("Use matching hybrid.teiEndpoint and adaptive.teiEndpoint");
            }
            try {
                store.ensureInitialIndex();
                fixture.indexCatalog(mapper.readTree(dataset.resolve("mock-material-goods-catalog.json").toFile()), embeddings, store);
                es.performRequest(new Request("POST", "/" + properties.getPhysicalIndex() + "/_refresh"));
                store.activateReadAlias();
                QueryProcessor processor = fixture.queryProcessor(fixture.readAliases(dataset.resolve("material-alias-seed.json")));
                HybridMaterialSearchService baseline = fixture.searchService(properties, store, embeddings, null);
                PythonJointMatcherClient joint = new PythonJointMatcherClient(properties, mapper, meters);
                StaticListableBeanFactory beans = new StaticListableBeanFactory(); beans.addBean("joint", joint);
                ConfidenceGate gate = new ConfidenceGate(properties, mapper);
                AdaptiveMaterialSearchService adaptive = new AdaptiveMaterialSearchService(baseline, store,
                    new MaterialAttributeValidator(new AttributeExtractor(), properties), gate,
                    beans.getBeanProvider(JointMatcherClient.class), properties, meters, mapper);
                ConfidenceGate forcedDelegate = new ConfidenceGate(new MaterialSearchProperties(), mapper);
                ConfidenceGate forced = spy(forcedDelegate);
                doAnswer(call -> forcedDelegate.evaluate(call.getArgument(0), call.getArgument(1), call.getArgument(2), false, call.getArgument(4)))
                    .when(forced).evaluate(any(), anyList(), any(), anyBoolean(), any());
                AdaptiveMaterialSearchService allJoint = new AdaptiveMaterialSearchService(baseline, store,
                    new MaterialAttributeValidator(new AttributeExtractor(), properties), forced,
                    beans.getBeanProvider(JointMatcherClient.class), properties, meters, mapper);
                List<QueryFeatures> features = new ArrayList<>();
                for (JsonNode query : queries) { features.add(processor.process(query.path("rawDescription").asText(), fixture.companyId())); }
                int batchSize = Integer.getInteger("adaptive.batchSize", 4);
                if (batchSize < 1 || limit < 1) { throw new IllegalArgumentException("Positive benchmark sizes required"); }
                List<Map<String, Object>> rows = new ArrayList<>();
                List<Long> baselineTimes = new ArrayList<>(), adaptiveTimes = new ArrayList<>(), allJointTimes = new ArrayList<>();
                for (int start = 0; start < features.size(); start += batchSize) {
                    List<QueryFeatures> chunk = features.subList(start, Math.min(features.size(), start + batchSize));
                    long began = System.nanoTime();
                    List<List<HybridMaterialCandidate>> baseResults = baseline.search(fixture.companyId(), "benchmark", chunk);
                    baselineTimes.add((System.nanoTime() - began) / 1_000_000);
                    began = System.nanoTime();
                    List<AdaptiveQueryResult> results = adaptive.search(fixture.companyId(), "benchmark", chunk);
                    adaptiveTimes.add((System.nanoTime() - began) / 1_000_000);
                    List<AdaptiveQueryResult> allResults = Collections.emptyList();
                    if (Boolean.getBoolean("adaptive.compareAllJoint")) {
                        began = System.nanoTime(); allResults = allJoint.search(fixture.companyId(), "benchmark", chunk);
                        allJointTimes.add((System.nanoTime() - began) / 1_000_000);
                    }
                    for (int i = 0; i < chunk.size(); i++) {
                        JsonNode query = queries.get(start + i); String expected = query.path("expectedMaterialGoodsId").asText("");
                        AdaptiveQueryResult result = results.get(i);
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("queryId", query.path("queryId").asText()); row.put("expectedNone", expected.isEmpty());
                        row.put("baselineCorrectAt1", !expected.isEmpty() && !baseResults.get(i).isEmpty() &&
                            expected.equals(baseResults.get(i).get(0).getDocument().getMaterialGoodsId()));
                        row.put("correct", correct(result, expected)); row.put("decision", result.getDecision());
                        row.put("gateBaselineCorrect", !expected.isEmpty() && expected.equals(result.getBaselineMaterialId()));
                        row.put("reason", result.getReason()); row.put("features", result.getFeatures());
                        row.put("noneProbability", result.getNoneProbability());
                        row.put("fallback", result.isFallback()); row.put("gatePolicyVersion", result.getGatePolicyVersion());
                        if (!allResults.isEmpty()) { row.put("allJointCorrect", correct(allResults.get(i), expected)); }
                        rows.add(row);
                    }
                }
                Map<String, Object> report = new LinkedHashMap<>();
                report.put("dataset_split", split); report.put("catalog", "isolated synthetic catalog v1");
                report.put("gate_score_source", ConfidenceGate.SCORE_SOURCE);
                report.put("embedding_model_id", embeddings.modelId()); report.put("model_id", properties.getJointMatcher().getModelId());
                report.put("checkpoint_sha256", properties.getJointMatcher().getCheckpointSha256()); report.put("batch_size", batchSize);
                report.put("query_count", rows.size()); report.put("baseline_correct", rows.stream().filter(r -> Boolean.TRUE.equals(r.get("baselineCorrectAt1"))).count());
                report.put("adaptive_correct", rows.stream().filter(r -> Boolean.TRUE.equals(r.get("correct"))).count());
                report.put("easy_count", rows.stream().filter(r -> r.get("decision") == AdaptiveQueryResult.Decision.BASELINE_SELECTED).count());
                report.put("fallback_count", rows.stream().filter(r -> Boolean.TRUE.equals(r.get("fallback"))).count());
                report.put("baseline_invoice_ms", timings(baselineTimes)); report.put("adaptive_invoice_ms", timings(adaptiveTimes));
                report.put("all_joint_invoice_ms", timings(allJointTimes)); report.put("results", rows);
                Path output = Paths.get(System.getProperty("adaptive.output", "benchmark/reports/adaptive-local/" + split + ".json"));
                Files.createDirectories(output.toAbsolutePath().getParent()); mapper.writeValue(output.toFile(), report);
                System.out.println("Adaptive benchmark: " + output + "; queries=" + rows.size() + "; correct=" + report.get("adaptive_correct") + "; easy=" + report.get("easy_count"));
            } finally {
                es.performRequest(new Request("DELETE", "/" + properties.getPhysicalIndex()));
                if (embeddings instanceof TeiEmbeddingProvider) { ((TeiEmbeddingProvider) embeddings).close(); }
            }
        }
    }

    private static boolean correct(AdaptiveQueryResult result, String expected) {
        return expected.isEmpty() ? result.isAbstention() : !result.isAbstention() && !result.getCandidates().isEmpty() &&
            expected.equals(result.getCandidates().get(0).getDocument().getMaterialGoodsId());
    }
    private static Map<String, Object> timings(List<Long> values) {
        if (values.isEmpty()) { return Map.of(); }
        List<Long> sorted = new ArrayList<>(values); Collections.sort(sorted);
        return Map.of("count", values.size(), "p50", sorted.get((int) Math.ceil(sorted.size() * 0.5) - 1),
            "p95", sorted.get((int) Math.ceil(sorted.size() * 0.95) - 1),
            "p99", sorted.get((int) Math.ceil(sorted.size() * 0.99) - 1), "total", values.stream().mapToLong(Long::longValue).sum());
    }
}
