package vn.softdreams.materialmatchingservice.benchmark;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import vn.softdreams.materialmatchingservice.query.AttributeExtractor;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;
import vn.softdreams.materialmatchingservice.search.*;

/** Read-only counterfactual replay of captured pools. No ES/SQL, inference or labels. */
class BaselineHistoryReplayTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void replayCapturedPoolsWithThesisIdentityGuards() throws Exception {
        Assumptions.assumeTrue(System.getProperty("review.history") != null, "History replay is opt-in");
        ch.qos.logback.classic.Logger rootLogger = (ch.qos.logback.classic.Logger)
            org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ch.qos.logback.classic.Level previousLevel = rootLogger.getLevel();
        rootLogger.setLevel(ch.qos.logback.classic.Level.WARN);
        try {
        Path history = Path.of(System.getProperty("review.history"));
        Path output = Path.of(System.getProperty("review.output", "target/baseline-history-replay.json"));
        if (Files.exists(output)) { throw new IllegalArgumentException("Use a new report path"); }
        Map<String, JsonNode> unique = new LinkedHashMap<>();
        try (java.io.BufferedReader reader = Files.newBufferedReader(history)) {
            String line;
            while ((line = reader.readLine()) != null) {
                JsonNode e = mapper.readTree(line);
                if (!"ADAPTIVE_QUERY".equals(e.path("eventType").asText()) || !e.path("query").isObject()) { continue; }
                String raw = e.path("query").path("originalText").asText();
                unique.put(e.path("sourceId").asText() + "|" + e.path("companyId").asText() + "|" +
                    java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFC).toLowerCase(java.util.Locale.ROOT)
                        .replaceAll("\\s+", " ").trim(), e);
            }
        }
        MaterialSearchProperties p = new MaterialSearchProperties();
        p.getAttributes().setEnabled(true);
        p.getAdaptive().setModelCodeRetrievalEnabled(true);
        p.getAdaptive().setRequireRetrievalEvidence(true);
        p.getAdaptive().setRejectUnsafeModelFallback(true);
        p.getAdaptive().setGatePolicyFile("classpath:config/adaptive/gate-entropy-synthetic-dev.v2.json");
        AttributeExtractor extractor = new AttributeExtractor();
        ConfidenceGate gate = new ConfidenceGate(p, mapper);
        List<Map<String, Object>> rows = new ArrayList<>();
        int beforeBaseline = 0, afterBaseline = 0;
        for (JsonNode e : unique.values()) {
            HybridMaterialSearchService baseline = mock(HybridMaterialSearchService.class);
            ElasticsearchMaterialStore store = mock(ElasticsearchMaterialStore.class);
            String raw = e.path("query").path("originalText").asText();
            JsonNode q = e.path("query");
            List<String> tokens = mapper.convertValue(q.path("tokens"), mapper.getTypeFactory().constructCollectionType(List.class, String.class));
            QueryFeatures query = new QueryFeatures(raw, q.path("semanticText").asText(), q.path("lexicalKey").asText(),
                q.path("retrievalText").asText(), tokens, extractor.extract(raw));
            List<HybridMaterialCandidate> pool = new ArrayList<>();
            for (JsonNode c : e.path("rrfTop20BeforeAttributes")) {
                pool.add(new HybridMaterialCandidate(document(c), c.path("score").asDouble(), c.path("exact").asBoolean(), 0,
                    c.path("rrfScore").asDouble(), 0));
            }
            HybridSearchBranches branches = new HybridSearchBranches(hits(e.path("retrieval").path("lexicalTop20")),
                hits(e.path("retrieval").path("semanticTop20")), e.path("retrieval").path("semanticAvailable").asBoolean());
            when(baseline.searchBaseline(any(), anyString(), anyList())).thenReturn(
                List.of(new HybridBaselineResult(e.path("sourceId").asText(), pool, branches)));
            when(store.uniqueExactCandidates(anyString(), anyString(), anyList())).thenAnswer(call -> {
                List<String> proof = new ArrayList<>();
                for (MaterialSearchDocument d : (List<MaterialSearchDocument>) call.getArgument(2)) {
                    proof.add("unique_literal_exact".equals(e.path("gate").path("reason").asText()) ? d.getMaterialGoodsId() : null);
                }
                return proof;
            });
            StaticListableBeanFactory beans = new StaticListableBeanFactory();
            beans.addBean("notInference", (JointMatcherClient) requests ->
                Collections.nCopies(requests.size(), JointMatchOutcome.failure("not_run_in_history_replay")));
            AdaptiveMaterialSearchService service = new AdaptiveMaterialSearchService(baseline, store,
                new MaterialAttributeValidator(extractor, p), gate, beans.getBeanProvider(JointMatcherClient.class),
                p, new SimpleMeterRegistry(), mapper);
            AdaptiveQueryResult result = service.search(UUID.fromString(e.path("companyId").asText()),
                e.path("routingKey").asText(), List.of(query)).get(0);
            boolean oldEasy = "BASELINE_SELECTED".equals(e.path("decision").asText());
            boolean newEasy = result.getDecision() == AdaptiveQueryResult.Decision.BASELINE_SELECTED;
            if (oldEasy) { beforeBaseline++; } if (newEasy) { afterBaseline++; }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("query", raw); row.put("baselineBefore", oldEasy); row.put("baselineAfter", newEasy);
            row.put("models", query.getAttributes().getModelCodes());
            row.put("specifications", query.getAttributes().getSpecifications());
            row.put("top1Before", e.path("shortlistTop5").path(0).path("materialGoodsName").asText());
            row.put("top1After", result.getCandidates().isEmpty() ? null : result.getCandidates().get(0).getDocument().getMaterialGoodsName());
            row.put("gateFeatures", result.getFeatures()); rows.add(row);
        }
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("mode", "CAPTURED_TOP20_REPLAY_NO_RETRIEVAL_NO_INFERENCE");
        report.put("queries", rows.size()); report.put("baselineBefore", beforeBaseline); report.put("baselineAfter", afterBaseline);
        report.put("accuracy", null); report.put("calibrationPerformed", false);
        report.put("limitations", "Captured pool limited to 20; cannot measure new BM25 boosts, full catalog recall or correctness without labels");
        report.put("rows", rows); Files.createDirectories(output.toAbsolutePath().getParent()); mapper.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), report);
        System.out.println("REPLAY queries=" + rows.size() + " baselineBefore=" + beforeBaseline + " baselineAfter=" + afterBaseline);
        } finally { rootLogger.setLevel(previousLevel); }
    }

    private MaterialSearchDocument document(JsonNode c) {
        MaterialSearchDocument d = new MaterialSearchDocument(); d.setMaterialGoodsId(c.path("materialGoodsId").asText());
        d.setMaterialGoodsCode(c.path("materialGoodsCode").asText()); d.setMaterialGoodsName(c.path("materialGoodsName").asText());
        return d;
    }

    private List<MaterialSearchHit> hits(JsonNode array) {
        List<MaterialSearchHit> hits = new ArrayList<>();
        for (JsonNode c : array) { hits.add(new MaterialSearchHit(document(c), c.path("rank").asInt(), c.path("score").asDouble())); }
        return hits;
    }
}
