package vn.softdreams.materialmatchingservice.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Paths;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.core.io.ClassPathResource;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;
import vn.softdreams.materialmatchingservice.query.QueryNormalizer;

@Component
public class ConfidenceGate {
    public static final String SCORE_SOURCE = "attribute-adjusted-rrf-top5.v1";
    private final JsonNode policy;
    private final String policyVersion;
    private final double temperature;
    private final double maximumEntropy;
    private final boolean requireRetrievalEvidence;

    public ConfidenceGate(MaterialSearchProperties properties, ObjectMapper mapper) throws IOException {
        requireRetrievalEvidence = properties.getAdaptive().isRequireRetrievalEvidence();
        String file = properties.getAdaptive().getGatePolicyFile();
        if (file == null || file.trim().isEmpty()) {
            policy = null;
            policyVersion = "exact-only.v1";
            temperature = 1d; // Diagnostic distribution only; never enables the fast path.
            maximumEntropy = 0d;
        } else {
            // The thesis policy ships with the application, including packaged WARs.
            // Explicit filesystem paths remain supported for separately calibrated policies.
            if (file.startsWith("classpath:")) {
                try (InputStream input = new ClassPathResource(file.substring("classpath:".length())).getInputStream()) {
                    policy = mapper.readTree(input);
                }
            } else {
                policy = mapper.readTree(Paths.get(file).toFile());
            }
            if (policy.path("schema_version").asInt() != 2 || !policy.path("calibrated").asBoolean() ||
                !"top5-score-entropy.v1".equals(policy.path("method").asText()) ||
                !SCORE_SOURCE.equals(policy.path("score_source").asText()) ||
                !properties.getEmbedding().getModelId().equals(policy.path("embedding_model_id").asText()) ||
                policy.path("policy_version").asText().isEmpty()) {
                throw new IllegalArgumentException("Expected a calibrated schema-v2 entropy gate policy for this embedding model");
            }
            temperature = requiredNumber(policy, "temperature");
            maximumEntropy = requiredNumber(policy, "max_normalized_entropy");
            if (temperature <= 0 || maximumEntropy < 0 || maximumEntropy >= 1) {
                throw new IllegalArgumentException("Entropy gate requires temperature > 0 and maximum entropy in [0,1)");
            }
            policyVersion = policy.path("policy_version").asText();
        }
    }

    public String getPolicyVersion() {
        return policyVersion + (requireRetrievalEvidence ? "+" + ProductIdentityEvidence.VERSION : "");
    }

    public GateDecision evaluate(QueryFeatures query, List<HybridMaterialCandidate> ranked,
        HybridSearchBranches branches, boolean uniqueLiteralExact, AttributeValidationResult topValidation) {
        Map<String, Object> features = features(query, ranked, branches, topValidation);
        if (ranked.isEmpty()) { return new GateDecision(false, "no_candidates", features); }
        if (topValidation.isHardRejected()) { return new GateDecision(false, "attribute_conflict", features); }
        long exactCount = ranked.stream().filter(HybridMaterialCandidate::isExact).count();
        if (exactCount > 1) { return new GateDecision(false, "multiple_exact", features); }
        if (uniqueLiteralExact && isLiteralExact(query, ranked.get(0))) {
            return new GateDecision(true, "unique_literal_exact", features);
        }
        if (!branches.isSemanticAvailable()) { return new GateDecision(false, "semantic_unavailable", features); }
        if (ranked.size() < 5) { return new GateDecision(false, "shortlist_too_small", features); }
        if (policy != null && exactCount == 0 && (Boolean) features.get("distributionValid") &&
            ranked.get(0).getScore() > ranked.get(1).getScore() &&
            number(features, "normalizedEntropy") <= maximumEntropy) {
            if (requireRetrievalEvidence && (!(Boolean) features.get("branchAgreement") ||
                !((Boolean) features.get("nameAnchorMatch") ||
                    (ProductIdentityEvidence.isModelOnlyQuery(query) && (Boolean) features.get("modelCodeAgreement"))) ||
                (!query.getAttributes().getModelCodes().isEmpty() && !(Boolean) features.get("modelCodeAgreement")))) {
                return new GateDecision(false, "retrieval_evidence_insufficient", features);
            }
            return new GateDecision(true, "concentrated_distribution", features);
        }
        return new GateDecision(false, policy == null ? "entropy_policy_unconfigured" : "diffuse_or_ambiguous_distribution", features);
    }

    private static double requiredNumber(JsonNode policy, String field) {
        JsonNode value = policy.get(field);
        if (value == null || !value.isNumber() || !Double.isFinite(value.asDouble())) {
            throw new IllegalArgumentException("Invalid entropy gate field: " + field);
        }
        return value.asDouble();
    }
    private static double number(Map<String, Object> values, String name) { return ((Number) values.get(name)).doubleValue(); }

    public static boolean isLiteralExact(QueryFeatures query, HybridMaterialCandidate candidate) {
        String raw = literal(query.getOriginalText());
        return !raw.isEmpty() && (raw.equals(literal(candidate.getDocument().getMaterialGoodsName())) ||
            raw.equals(literal(candidate.getDocument().getMaterialGoodsCode())));
    }

    private static String literal(String value) {
        // No punctuation/whitespace folding: uniqueness is proved against complete keyword values.
        return Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }

    private Map<String, Object> features(QueryFeatures query, List<HybridMaterialCandidate> ranked,
        HybridSearchBranches branches, AttributeValidationResult validation) {
        Map<String, Object> result = new LinkedHashMap<>();
        String topId = ranked.isEmpty() ? "" : ranked.get(0).getDocument().getMaterialGoodsId();
        List<MaterialSearchHit> lexical = branches.getLexical(), semantic = branches.getSemantic();
        boolean agreement = lexical.size() >= 2 && semantic.size() >= 2 &&
            topId.equals(lexical.get(0).getDocument().getMaterialGoodsId()) &&
            topId.equals(semantic.get(0).getDocument().getMaterialGoodsId());
        double lexicalTop = lexical.isEmpty() ? 0 : lexical.get(0).getScore();
        double semanticTop = semantic.isEmpty() ? 0 : semantic.get(0).getScore();
        double lexicalGap = lexical.size() < 2 ? 0 : Math.max(0, (lexicalTop - lexical.get(1).getScore()) / Math.max(1e-9, Math.abs(lexicalTop)));
        double semanticGap = semantic.size() < 2 ? 0 : Math.max(0, semanticTop - semantic.get(1).getScore());
        Set<String> tokens = new HashSet<>(query.getTokens());
        String name = ranked.isEmpty() ? "" : ranked.get(0).getDocument().getMaterialGoodsName();
        QueryNormalizer normalizer = new QueryNormalizer();
        Set<String> candidateTokens = new HashSet<>(normalizer.tokenize(normalizer.toUnaccentedLower(name)));
        Set<String> overlap = new HashSet<>(tokens); overlap.retainAll(candidateTokens);
        result.put("candidateCount", ranked.size());
        result.put("exactCount", ranked.stream().filter(HybridMaterialCandidate::isExact).count());
        result.put("semanticAvailable", branches.isSemanticAvailable());
        result.put("branchAgreement", agreement);
        result.put("lexicalRelativeGap", lexicalGap);
        result.put("semanticScore", semanticTop);
        result.put("semanticGap", semanticGap);
        result.put("tokenCoverage", tokens.isEmpty() ? 0d : overlap.size() / (double) tokens.size());
        result.put("lexicalSimilarity", ranked.isEmpty() ? 0d : ranked.get(0).getLexicalTieBreak());
        result.put("rankingGap", ranked.size() < 2 ? 0d : ranked.get(0).getScore() - ranked.get(1).getScore());
        result.put("hardConflict", validation.isHardRejected());
        result.put("retrievalEvidenceRequired", requireRetrievalEvidence);
        result.put("identityEvidenceVersion", ProductIdentityEvidence.VERSION);
        result.put("nameAnchorMatch", !ranked.isEmpty() && ProductIdentityEvidence.nameAnchorMatches(query, ranked.get(0).getDocument()));
        result.put("modelCodeAgreement", !ranked.isEmpty() && ProductIdentityEvidence.modelMatches(query, ranked.get(0).getDocument()));
        result.put("modelOnlyQuery", ProductIdentityEvidence.isModelOnlyQuery(query));
        List<Double> scores = new ArrayList<>();
        boolean valid = ranked.size() >= 5;
        for (int i = 0; i < Math.min(5, ranked.size()); i++) {
            double score = ranked.get(i).getScore();
            if (!Double.isFinite(score) || score < 0 || score > 1 ||
                (i > 0 && score > ranked.get(i - 1).getScore())) { valid = false; }
            if (Double.isFinite(score)) { scores.add(score); }
        }
        result.put("scoreSource", SCORE_SOURCE);
        result.put("baselineScores", scores);
        result.put("distributionValid", valid);
        result.put("temperature", temperature);
        result.put("entropyCalibrated", policy != null);
        result.put("maxNormalizedEntropy", maximumEntropy);
        if (valid) {
            // Stable softmax of ranking scores. These weights are not probabilities of correctness.
            List<Double> weights = new ArrayList<>();
            double sum = 0;
            for (double score : scores) {
                double weight = Math.exp((score - scores.get(0)) / temperature);
                weights.add(weight); sum += weight;
            }
            List<Double> probabilities = new ArrayList<>();
            double entropy = 0;
            for (double weight : weights) {
                double probability = weight / sum;
                probabilities.add(probability);
                if (probability > 0) { entropy -= probability * Math.log(probability); }
            }
            double normalized = Math.max(0d, Math.min(1d, entropy / Math.log(5)));
            result.put("baselineDistribution", probabilities);
            result.put("normalizedEntropy", normalized);
            result.put("concentrationConfidence", 1d - normalized);
        }
        return result;
    }

    public static class GateDecision {
        private final boolean easy;
        private final String reason;
        private final Map<String, Object> features;
        GateDecision(boolean easy, String reason, Map<String, Object> features) {
            this.easy = easy; this.reason = reason; this.features = Map.copyOf(features);
        }
        public boolean isEasy() { return easy; }
        public String getReason() { return reason; }
        public Map<String, Object> getFeatures() { return features; }
    }
}
