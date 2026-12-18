package vn.softdreams.materialmatchingservice.search;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;

class ConfidenceGateTest {
    @Test
    void sharedVehicleModelCannotSubstituteForTheProductType() throws Exception {
        properties.getAdaptive().setRequireRetrievalEvidence(true);
        ConfidenceGate gate = calibratedGate(0.1, 0.5);
        String text = "Mobin sườn Honda C100";
        QueryFeatures query = new QueryFeatures(text, text, text, text, List.of("mobin", "suon", "honda", "c100"),
            new vn.softdreams.materialmatchingservice.query.AttributeExtractor().extract(text));
        List<HybridMaterialCandidate> candidates = new ArrayList<>(ranked());
        candidates.set(0, new HybridMaterialCandidate(document("a", "Sơ cấp + thứ cấp C100"), 0.99, false, 0.95));
        ConfidenceGate.GateDecision result = gate.evaluate(query, candidates, branches(true), false, new AttributeValidationResult());
        assertThat(result.getFeatures().get("modelCodeAgreement")).isEqualTo(true);
        assertThat(result.getFeatures().get("nameAnchorMatch")).isEqualTo(false);
        assertThat(result.isEasy()).isFalse();
    }

    @Test
    void guardedEntropyRequiresIdentityAndBranchAgreement() throws Exception {
        properties.getAdaptive().setRequireRetrievalEvidence(true);
        ConfidenceGate gate = calibratedGate(0.1, 0.5);
        assertThat(gate.evaluate(query(), ranked(), new HybridSearchBranches(List.of(), List.of(), true),
            false, new AttributeValidationResult()).isEasy()).isFalse();
        QueryFeatures battery = new QueryFeatures("Ắc quy GS GTZ6V", "ắc quy gs gtz6v", "AC QUY GS GTZ6V",
            "ac quy gs gtz6v", List.of("ac", "quy", "gs", "gtz6v"), new vn.softdreams.materialmatchingservice.query.AttributeExtractor().extract("Ắc quy GS GTZ6V"));
        ConfidenceGate.GateDecision wrongCategory = gate.evaluate(battery, ranked(), branches(true), false, new AttributeValidationResult());
        assertThat(wrongCategory.isEasy()).isFalse();
        assertThat(wrongCategory.getReason()).isEqualTo("retrieval_evidence_insufficient");
        assertThat(gate.getPolicyVersion()).endsWith("+identity-guard.v2");
        assertThat(gate.evaluate(query(), ranked(), branches(true), false, new AttributeValidationResult()).isEasy()).isTrue();
    }

    @Test
    void guardedEntropyCannotAcceptAnotherSparkPlugModel() throws Exception {
        properties.getAdaptive().setRequireRetrievalEvidence(true);
        ConfidenceGate gate = calibratedGate(0.1, 0.5);
        String text = "Bugi NGK CPR6EA-9";
        QueryFeatures query = new QueryFeatures(text, text, text, text, List.of("bugi", "ngk", "cpr6ea-9"),
            new vn.softdreams.materialmatchingservice.query.AttributeExtractor().extract(text));
        List<HybridMaterialCandidate> candidates = new ArrayList<>(ranked());
        candidates.set(0, new HybridMaterialCandidate(document("a", "Bugi NGK CPR8EA"), 0.99, false, 0.95));
        assertThat(gate.evaluate(query, candidates, branches(true), false, new AttributeValidationResult()).isEasy()).isFalse();
        candidates.set(0, new HybridMaterialCandidate(document("a", text), 0.99, false, 0.95));
        assertThat(gate.evaluate(query, candidates, branches(true), false, new AttributeValidationResult()).isEasy()).isTrue();
    }

    @TempDir Path directory;
    private final MaterialSearchProperties properties = new MaterialSearchProperties();
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void bundledThesisPolicyKeepsConcentratedScoresAndDelegatesCloseScores() throws Exception {
        properties.getAdaptive().setGatePolicyFile("classpath:config/adaptive/gate-entropy-synthetic-dev.v2.json");
        ConfidenceGate gate = new ConfidenceGate(properties, mapper);
        ConfidenceGate.GateDecision concentrated = gate.evaluate(query(), ranked(), branches(true), false, new AttributeValidationResult());
        assertThat(concentrated.isEasy()).isTrue();
        assertThat(concentrated.getReason()).isEqualTo("concentrated_distribution");
        ConfidenceGate.GateDecision close = gate.evaluate(query(), ranked(0.99, 0.98, 0.97, 0.96, 0.95),
            branches(true), false, new AttributeValidationResult());
        assertThat(close.isEasy()).isFalse();
        assertThat(close.getFeatures().get("temperature")).isEqualTo(0.05d);
        assertThat(close.getFeatures().get("maxNormalizedEntropy")).isEqualTo(0.74d);
        assertThat((double) close.getFeatures().get("normalizedEntropy")).isGreaterThan(0.74d);
    }

    @Test
    void missingBundledPolicyFailsInsteadOfSilentlyDisablingGate() {
        properties.getAdaptive().setGatePolicyFile("classpath:config/adaptive/missing-policy.json");
        assertThatThrownBy(() -> new ConfidenceGate(properties, mapper)).isInstanceOf(java.io.IOException.class);
    }

    @Test
    void missingCalibrationKeepsExactOnlyAndRecordsScores() throws Exception {
        ConfidenceGate gate = new ConfidenceGate(properties, mapper);
        ConfidenceGate.GateDecision result = gate.evaluate(query(), ranked(), branches(true), false, new AttributeValidationResult());
        assertThat(result.isEasy()).isFalse();
        assertThat(result.getFeatures().get("branchAgreement")).isEqualTo(true);
        assertThat(result.getFeatures().get("baselineScores")).isEqualTo(List.of(0.99, 0.1, 0.08, 0.06, 0.02));
        assertThat(result.getFeatures().get("entropyCalibrated")).isEqualTo(false);
        assertThat(gate.getPolicyVersion()).isEqualTo("exact-only.v1");
    }

    @Test
    void concentratedOutputSkipsModelAndDiffuseOutputUsesModel() throws Exception {
        ConfidenceGate gate = calibratedGate(0.1, 0.5);
        assertThat(gate.evaluate(query(), ranked(), branches(true), false, new AttributeValidationResult()).isEasy()).isTrue();
        ConfidenceGate.GateDecision diffuse = gate.evaluate(query(), ranked(0.99, 0.98, 0.97, 0.96, 0.95),
            branches(true), false, new AttributeValidationResult());
        assertThat(diffuse.isEasy()).isFalse();
        assertThat((double) diffuse.getFeatures().get("normalizedEntropy")).isGreaterThan(0.99);
        assertThat(diffuse.getReason()).isEqualTo("diffuse_or_ambiguous_distribution");
    }

    @Test
    void concentrationDoesNotRequireTheOldBranchAgreementRules() throws Exception {
        ConfidenceGate gate = calibratedGate(0.1, 0.5);
        HybridSearchBranches disagree = new HybridSearchBranches(List.of(), List.of(), true);
        ConfidenceGate.GateDecision decision = gate.evaluate(query(), ranked(), disagree, false, new AttributeValidationResult());
        assertThat(decision.isEasy()).isTrue();
        assertThat(decision.getFeatures().get("branchAgreement")).isEqualTo(false);
    }

    @Test
    void concentratedOutputCannotBypassMissingSemanticOrHardConflict() throws Exception {
        ConfidenceGate gate = calibratedGate(0.1, 0.5);
        assertThat(gate.evaluate(query(), ranked(), branches(false), false, new AttributeValidationResult()).isEasy()).isFalse();
        AttributeValidationResult conflict = new AttributeValidationResult(); conflict.hardConflict("measurement");
        assertThat(gate.evaluate(query(), ranked(), branches(true), false, conflict).isEasy()).isFalse();
    }

    @Test
    void tiesShortlistsAndInvalidScoresNeverTakeTheEntropyFastPath() throws Exception {
        ConfidenceGate gate = calibratedGate(0.005, 0.99);
        for (List<HybridMaterialCandidate> candidates : List.of(ranked(0.9, 0.9, 0, 0, 0), ranked(0.9, 0.1),
            ranked(Double.NaN, 0.1, 0, 0, 0), ranked(0.9, 0.1, -0.1, 0, 0), ranked(0.9, 0.95, 0.1, 0, 0))) {
            assertThat(gate.evaluate(query(), candidates, branches(true), false, new AttributeValidationResult()).isEasy()).isFalse();
        }
    }

    @Test
    void unverifiedExactCannotBecomeAnEntropyMatch() throws Exception {
        ConfidenceGate gate = calibratedGate(0.1, 0.5);
        List<HybridMaterialCandidate> candidates = new ArrayList<>(ranked());
        candidates.set(0, new HybridMaterialCandidate(document("a", "But bi"), 0.99, true, 1));
        assertThat(gate.evaluate(query(), candidates, branches(true), false, new AttributeValidationResult()).isEasy()).isFalse();
        assertThat(gate.evaluate(query(), candidates, branches(false), true, new AttributeValidationResult()).getReason())
            .isEqualTo("unique_literal_exact");
        candidates.set(1, new HybridMaterialCandidate(document("b", "But bi"), 0.1, true, 1));
        assertThat(gate.evaluate(query(), candidates, branches(true), true, new AttributeValidationResult()).isEasy()).isFalse();
    }

    @Test
    void entropyUsesOnlyTopFiveAndMatchesPythonReference() throws Exception {
        ConfidenceGate gate = calibratedGate(0.1, 0.5);
        ConfidenceGate.GateDecision decision = gate.evaluate(query(), ranked(0.9, 0.6, 0.4, 0.2, 0.1, 0.001),
            branches(true), false, new AttributeValidationResult());
        assertThat((double) decision.getFeatures().get("normalizedEntropy")).isCloseTo(0.14774727415660105, within(1e-12));
        assertThat((List<?>) decision.getFeatures().get("baselineDistribution")).hasSize(5);
        ConfidenceGate.GateDecision uniform = gate.evaluate(query(), ranked(0.5, 0.5, 0.5, 0.5, 0.5),
            branches(true), false, new AttributeValidationResult());
        assertThat((double) uniform.getFeatures().get("normalizedEntropy")).isCloseTo(1d, within(1e-12));
    }

    @Test
    void rejectsStalePolicyAndInvalidTemperatureOrThreshold() throws Exception {
        calibratedGate(0.1, 0.5);
        properties.getEmbedding().setModelId("different-revision");
        assertThatThrownBy(() -> new ConfidenceGate(properties, mapper)).isInstanceOf(IllegalArgumentException.class);
        for (double temperature : new double[] {0, -1, Double.NaN, Double.POSITIVE_INFINITY}) {
            assertThatThrownBy(() -> calibratedGate(temperature, 0.5)).isInstanceOf(IllegalArgumentException.class);
        }
        for (double threshold : new double[] {-0.1, 1, Double.NaN}) {
            assertThatThrownBy(() -> calibratedGate(0.1, threshold)).isInstanceOf(IllegalArgumentException.class);
        }
        Path old = directory.resolve("old.json");
        mapper.writeValue(old.toFile(), Map.of("schema_version", 1, "calibrated", true));
        properties.getAdaptive().setGatePolicyFile(old.toString());
        assertThatThrownBy(() -> new ConfidenceGate(properties, mapper)).isInstanceOf(IllegalArgumentException.class);
    }

    private ConfidenceGate calibratedGate(double temperature, double threshold) throws Exception {
        Path policy = directory.resolve("policy.json");
        mapper.writeValue(policy.toFile(), Map.of("schema_version", 2, "calibrated", true,
            "policy_version", "dev-test.v2", "embedding_model_id", properties.getEmbedding().getModelId(),
            "method", "top5-score-entropy.v1", "score_source", ConfidenceGate.SCORE_SOURCE,
            "temperature", temperature, "max_normalized_entropy", threshold));
        properties.getAdaptive().setGatePolicyFile(policy.toString());
        return new ConfidenceGate(properties, mapper);
    }

    private QueryFeatures query() { return new QueryFeatures("But bi", "but bi", "BUT BI", List.of("but", "bi"), Map.of()); }
    private MaterialSearchDocument document(String id, String name) {
        MaterialSearchDocument document = new MaterialSearchDocument(); document.setMaterialGoodsId(id); document.setMaterialGoodsName(name); return document;
    }
    private List<HybridMaterialCandidate> ranked() { return ranked(0.99, 0.1, 0.08, 0.06, 0.02); }
    private List<HybridMaterialCandidate> ranked(double... scores) {
        List<HybridMaterialCandidate> result = new ArrayList<>();
        for (int i = 0; i < scores.length; i++) {
            result.add(new HybridMaterialCandidate(document(String.valueOf((char) ('a' + i)), i == 0 ? "But bi xanh" : "Other " + i), scores[i], false, 0.95));
        }
        return result;
    }
    private HybridSearchBranches branches(boolean available) {
        return new HybridSearchBranches(List.of(new MaterialSearchHit(document("a", "But bi xanh"), 1, 10), new MaterialSearchHit(document("b", "Giay A4"), 2, 2)),
            List.of(new MaterialSearchHit(document("a", "But bi xanh"), 1, 0.95), new MaterialSearchHit(document("b", "Giay A4"), 2, 0.6)), available);
    }
}
