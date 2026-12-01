package vn.softdreams.materialmatchingservice.search;

import java.util.List;
import java.util.Map;

public class AdaptiveQueryResult {
    public enum Decision { BASELINE_SELECTED, MODEL_SELECTED, MODEL_NONE, MODEL_REVIEW,
        MODEL_UNAVAILABLE, INSUFFICIENT_CANDIDATES, NO_CANDIDATES, EMPTY_QUERY }
    private final Decision decision;
    private final List<HybridMaterialCandidate> candidates;
    private final String reason;
    private final String gatePolicyVersion;
    private final Map<String, Object> features;
    private final Double noneProbability;
    private final String baselineMaterialId;
    private final JointMatchOutcome jointOutcome;
    public AdaptiveQueryResult(Decision decision, List<HybridMaterialCandidate> candidates, String reason,
        String gatePolicyVersion, Map<String, Object> features, Double noneProbability) {
        this(decision, candidates, reason, gatePolicyVersion, features, noneProbability,
            candidates.isEmpty() ? null : candidates.get(0).getDocument().getMaterialGoodsId(), null);
    }
    private AdaptiveQueryResult(Decision decision, List<HybridMaterialCandidate> candidates, String reason,
        String gatePolicyVersion, Map<String, Object> features, Double noneProbability, String baselineMaterialId,
        JointMatchOutcome jointOutcome) {
        this.decision = decision;
        this.candidates = List.copyOf(candidates);
        this.reason = reason;
        this.gatePolicyVersion = gatePolicyVersion;
        this.features = Map.copyOf(features);
        this.noneProbability = noneProbability;
        this.baselineMaterialId = baselineMaterialId;
        this.jointOutcome = jointOutcome;
    }
    public Decision getDecision() { return decision; }
    public List<HybridMaterialCandidate> getCandidates() { return candidates; }
    public String getReason() { return reason; }
    public String getGatePolicyVersion() { return gatePolicyVersion; }
    public Map<String, Object> getFeatures() { return features; }
    public Double getNoneProbability() { return noneProbability; }
    public String getBaselineMaterialId() { return baselineMaterialId; }
    public JointMatchOutcome getJointOutcome() { return jointOutcome; }
    public AdaptiveQueryResult withBaselineMaterialId(String id) {
        return new AdaptiveQueryResult(decision, candidates, reason, gatePolicyVersion, features, noneProbability, id, jointOutcome);
    }
    public AdaptiveQueryResult withJointOutcome(JointMatchOutcome value) {
        return new AdaptiveQueryResult(decision, candidates, reason, gatePolicyVersion, features, noneProbability, baselineMaterialId, value);
    }
    public boolean isAbstention() { return decision == Decision.MODEL_NONE || decision == Decision.MODEL_REVIEW || decision == Decision.EMPTY_QUERY; }
    public boolean needsLegacyFallback() { return decision == Decision.NO_CANDIDATES; }
    public boolean isFallback() { return needsLegacyFallback() || decision == Decision.MODEL_UNAVAILABLE ||
        decision == Decision.INSUFFICIENT_CANDIDATES || "insufficient_candidates".equals(reason) ||
        (jointOutcome != null && !jointOutcome.isSuccess()); }
    public boolean protectsFromHabit() { return decision == Decision.MODEL_SELECTED || isAbstention(); }
}
