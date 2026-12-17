package vn.softdreams.materialmatchingservice.benchmark;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import vn.softdreams.materialmatchingservice.query.AttributeExtractor;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;
import vn.softdreams.materialmatchingservice.search.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** Opt-in measurement of the actual do-an router; never replaces the serving gate. */
public final class ConfidenceGateHarness extends GrpcLatencyHarness {
    final AdaptiveMaterialSearchService adaptive;

    ConfidenceGateHarness(Path output) throws Exception {
        super(output);
        properties.setMode(MaterialSearchProperties.Mode.ADAPTIVE);
        properties.getAdaptive().setGatePolicyFile(
            "classpath:config/adaptive/gate-entropy-synthetic-dev.v2.json");
        properties.getAdaptive().setMinimumSelectProbability(0);
        properties.getAdaptive().setMinimumSelectMargin(0);
        ConfidenceGate gate = spy(new ConfidenceGate(properties, JSON));
        doAnswer(call -> {
            ConfidenceGate.GateDecision decision = (ConfidenceGate.GateDecision) call.callRealMethod();
            List<HybridMaterialCandidate> pool = call.getArgument(1);
            QueryFeatures query = call.getArgument(0);
            List<String> ids = new ArrayList<>();
            for (int i = 0; i < Math.min(5, pool.size()); i++) {
                ids.add(pool.get(i).getDocument().getMaterialGoodsId());
            }
            MatchingTrace.event("gate_decision", Map.of(
                "query", query.getOriginalText(), "easy", decision.isEasy(),
                "reason", decision.getReason(), "candidate_ids", ids,
                "features", decision.getFeatures(), "policy", gate.getPolicyVersion()));
            return decision;
        }).when(gate).evaluate(any(), anyList(), any(), anyBoolean(), any());
        doAnswer(call -> {
            long began = System.nanoTime();
            Object result = call.callRealMethod();
            MatchingTrace.event("retrieval", Map.of("ms", elapsed(began)));
            return result;
        }).when(baseline).searchBaseline(any(), anyString(), anyList());
        JointMatcherClient observedClient = input -> {
            MatchingTrace.event("joint_requested", Map.of("groups", input.size()));
            List<JointMatchOutcome> outcomes = joint.match(input);
            int completed = 0;
            for (int i = 0; i < outcomes.size(); i++) {
                JointMatchOutcome outcome = outcomes.get(i);
                if (outcome.isSuccess()) { completed++; }
                else { MatchingTrace.event("inference_failure", Map.of(
                    "reason", outcome.getFailureReason(), "model_query_id", input.get(i).getQueryId())); }
            }
            MatchingTrace.event("inference_completed", Map.of("groups", completed));
            return outcomes;
        };
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("joint", observedClient);
        adaptive = new AdaptiveMaterialSearchService(baseline, store,
            new MaterialAttributeValidator(new AttributeExtractor(), properties), gate,
            beans.getBeanProvider(JointMatcherClient.class), properties, meters, JSON);
        adaptive.validateConfiguration();
        write(output.resolve("effective-gate-config.json"), Map.of(
            "policy", gate.getPolicyVersion(), "temperature", 0.05, "maximum_entropy", 0.74,
            "minimum_select_probability", 0, "minimum_select_margin", 0,
            "implementation", "production AdaptiveMaterialSearchService and ConfidenceGate",
            "record_config_mmbert_means", "baseline + mmBERT with ConfidenceGate"));
    }

    /** Parent RPC adapter delegates to the real gated service in this harness only. */
    @Override List<AdaptiveQueryResult> allJoint(UUID company, String routing, List<QueryFeatures> features) {
        List<AdaptiveQueryResult> results = adaptive.search(company, routing, features);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < results.size(); i++) {
            AdaptiveQueryResult result = results.get(i);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("query_index", i); row.put("decision", result.getDecision().name());
            row.put("reason", result.getReason()); row.put("fallback", result.isFallback());
            row.put("baseline_id", result.getBaselineMaterialId());
            row.put("selected_id", result.isAbstention() || result.getCandidates().isEmpty() ? null :
                result.getCandidates().get(0).getDocument().getMaterialGoodsId());
            row.put("model_called", result.getJointOutcome() != null);
            row.put("model_completed", result.getJointOutcome() != null && result.getJointOutcome().isSuccess());
            rows.add(row);
        }
        MatchingTrace.event("adaptive_decisions", Map.of("rows", rows));
        return results;
    }

    void measureGate(boolean smoke) throws Exception {
        startServers();
        if (smoke) {
            for (String config : channels.keySet()) {
                request(config, "gate-smoke", "smoke", 5, 1, chunk(dev, 0, 5));
            }
            return;
        }
        for (String config : channels.keySet()) { warm(config, 5, true); }
        for (int round = 0; round < 3; round++) {
            for (String config : round % 2 == 0 ? List.of("baseline", "mmbert") : List.of("mmbert", "baseline")) {
                warm(config, 5, false);
                cell(config, "warm", 5, 1, round, 0);
            }
        }
        write(output.resolve("measurement-complete.json"), Map.of("completed", true,
            "routing", "production ConfidenceGate", "epoch_ms", System.currentTimeMillis()));
    }

    public static void main(String[] args) throws Exception {
        ((ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME))
            .setLevel(ch.qos.logback.classic.Level.WARN);
        try (ConfidenceGateHarness harness = new ConfidenceGateHarness(Paths.get(System.getProperty("latency.output")))) {
            harness.measureGate("smoke".equals(args[0]));
        }
    }
}
