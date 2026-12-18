package vn.softdreams.materialmatchingservice.search;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.micrometer.core.instrument.MeterRegistry;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;
import static vn.softdreams.materialmatchingservice.search.AdaptiveQueryResult.Decision.*;

@Service
@ConditionalOnProperty(prefix = "material-matching.search", name = "enabled", havingValue = "true")
public class AdaptiveMaterialSearchService {
    private static final Logger log = LoggerFactory.getLogger(AdaptiveMaterialSearchService.class);
    private static final Logger latencyLog = LoggerFactory.getLogger("MATERIAL_MATCH_LATENCY");
    private static final Logger traceLog = LoggerFactory.getLogger("MATERIAL_ADAPTIVE_TRACE");
    private final HybridMaterialSearchService baseline;
    private final ElasticsearchMaterialStore store;
    private final MaterialAttributeValidator validator;
    private final ConfidenceGate gate;
    private final ObjectProvider<JointMatcherClient> client;
    private final MaterialSearchProperties properties;
    private final MeterRegistry meters;
    private final ObjectMapper mapper;

    public AdaptiveMaterialSearchService(HybridMaterialSearchService baseline, ElasticsearchMaterialStore store,
        MaterialAttributeValidator validator, ConfidenceGate gate, ObjectProvider<JointMatcherClient> client,
        MaterialSearchProperties properties, MeterRegistry meters, ObjectMapper mapper) {
        this.baseline = baseline; this.store = store; this.validator = validator; this.gate = gate;
        this.client = client; this.properties = properties; this.meters = meters; this.mapper = mapper;
    }

    @PostConstruct
    public void validateConfiguration() {
        for (double threshold : new double[] {properties.getAdaptive().getMinimumSelectProbability(),
            properties.getAdaptive().getMinimumSelectMargin()}) {
            if (!Double.isFinite(threshold) || threshold < 0 || threshold > 1) {
                throw new IllegalArgumentException("Adaptive decision thresholds must be in [0,1]");
            }
        }
        boolean enabled = properties.getMode() == MaterialSearchProperties.Mode.ADAPTIVE ||
            (properties.getOnlineEvaluation().isEnabled() &&
                (properties.getOnlineEvaluation().getControlMode() == MaterialSearchProperties.Mode.ADAPTIVE ||
                 properties.getOnlineEvaluation().getTreatmentMode() == MaterialSearchProperties.Mode.ADAPTIVE));
        if (enabled && (!properties.getEmbedding().isEnabled() || !properties.getAttributes().isEnabled() ||
            !properties.getJointMatcher().isEnabled())) {
            throw new IllegalArgumentException("ADAPTIVE requires embedding, attributes and joint-matcher enabled");
        }
        log.info("Matching mode={} jointMatcherEnabled={} jointEndpoint={} gatePolicy={} rerankerEnabled={}",
            properties.getMode(), properties.getJointMatcher().isEnabled(), properties.getJointMatcher().getEndpoint(),
            gate.getPolicyVersion(), properties.getReranker().isEnabled());
    }

    public boolean isReady() { return baseline.isReady(); }

    public List<AdaptiveQueryResult> search(UUID companyId, String routingKey, List<QueryFeatures> features) {
        long started = System.nanoTime();
        List<AdaptiveQueryResult> results = new ArrayList<>(Collections.nCopies(features.size(), null));
        List<QueryFeatures> searchable = new ArrayList<>();
        List<Integer> indexes = new ArrayList<>();
        for (int i = 0; i < features.size(); i++) {
            QueryFeatures feature = features.get(i);
            if (feature == null || feature.getOriginalText() == null || feature.getOriginalText().trim().isEmpty()) {
                results.set(i, result(EMPTY_QUERY, Collections.emptyList(), "empty_query", Map.of(), null));
            } else { searchable.add(feature); indexes.add(i); }
        }
        if (searchable.isEmpty()) { return results; }
        List<HybridBaselineResult> retrieved = baseline.searchBaseline(companyId, routingKey, searchable);
        long gateStarted = System.nanoTime();
        List<List<HybridMaterialCandidate>> pools = new ArrayList<>();
        List<Map<String, AttributeValidationResult>> validations = new ArrayList<>();
        List<MaterialSearchDocument> exactDocuments = new ArrayList<>();
        List<Integer> exactIndexes = new ArrayList<>();
        for (int i = 0; i < retrieved.size(); i++) {
            Map<String, AttributeValidationResult> validation = new HashMap<>();
            List<HybridMaterialCandidate> pool = new ArrayList<>();
            for (HybridMaterialCandidate candidate : retrieved.get(i).getCandidates()) {
                AttributeValidationResult attributes = validator.validate(searchable.get(i), candidate.getDocument());
                validation.put(candidate.getDocument().getMaterialGoodsId(), attributes);
                double penalty = attributes.getPenalty() + (attributes.isHardRejected() ?
                    Math.max(0, properties.getAttributes().getHardPenalty()) : 0);
                pool.add(candidate.withAttributeScore(Math.max(0, candidate.getScore() - penalty), penalty));
            }
            pool.sort(Comparator.comparingDouble(HybridMaterialCandidate::getScore).reversed()
                .thenComparing(Comparator.comparingDouble(HybridMaterialCandidate::getLexicalTieBreak).reversed())
                .thenComparing(value -> value.getDocument().getMaterialGoodsId()));
            if (properties.getAdaptive().isModelCodeRetrievalEnabled()) {
                QueryFeatures query = searchable.get(i);
                Map<String, Boolean> identityMatches = new HashMap<>();
                for (HybridMaterialCandidate candidate : pool) {
                    String id = candidate.getDocument().getMaterialGoodsId();
                    identityMatches.put(id, !validation.get(id).isHardRejected() &&
                        ProductIdentityEvidence.modelMatches(query, candidate.getDocument()));
                }
                pool.sort(Comparator.comparingInt((HybridMaterialCandidate candidate) -> {
                    String id = candidate.getDocument().getMaterialGoodsId();
                    if (candidate.isExact() && !validation.get(id).isHardRejected()) { return 2; }
                    if (!validation.get(id).isHardRejected() && ProductIdentityEvidence.fullNameMatches(query, candidate.getDocument())) { return 2; }
                    return identityMatches.get(id) ? 1 : 0;
                }).reversed());
            }
            pools.add(pool); validations.add(validation);
            if (!pool.isEmpty() && ConfidenceGate.isLiteralExact(searchable.get(i), pool.get(0)) &&
                !validation.get(pool.get(0).getDocument().getMaterialGoodsId()).isHardRejected()) {
                exactDocuments.add(pool.get(0).getDocument()); exactIndexes.add(i);
            }
        }
        HashSet<Integer> verifiedExact = new HashSet<>();
        if (!exactDocuments.isEmpty()) {
            try {
                List<String> unique = store.uniqueExactCandidates(retrieved.get(0).getSourceId(), companyId.toString(), exactDocuments);
                for (int i = 0; i < exactIndexes.size(); i++) {
                    if (i < unique.size() && unique.get(i) != null) { verifiedExact.add(exactIndexes.get(i)); }
                }
            } catch (RuntimeException error) {
                meters.counter("material_matching.adaptive.fallback", "reason", "exact_verification_unavailable").increment();
            }
        }
        List<JointMatchRequest> requests = new ArrayList<>();
        List<Integer> hardIndexes = new ArrayList<>();
        List<ConfidenceGate.GateDecision> decisions = new ArrayList<>();
        for (int i = 0; i < searchable.size(); i++) {
            final int queryIndex = i;
            List<HybridMaterialCandidate> pool = pools.get(i);
            AttributeValidationResult attributes = pool.isEmpty() ? new AttributeValidationResult() :
                validations.get(i).get(pool.get(0).getDocument().getMaterialGoodsId());
            ConfidenceGate.GateDecision decision = gate.evaluate(searchable.get(i), pool, retrieved.get(i).getBranches(), verifiedExact.contains(i), attributes);
            decisions.add(decision);
            List<HybridMaterialCandidate> shortlist = new ArrayList<>(pool.subList(0, Math.min(5, pool.size())));
            int index = indexes.get(i);
            if (pool.isEmpty()) {
                results.set(index, result(NO_CANDIDATES, shortlist, "no_candidates", decision.getFeatures(), null));
            } else if (decision.isEasy()) {
                results.set(index, result(BASELINE_SELECTED, shortlist, decision.getReason(), decision.getFeatures(), null));
            } else if (properties.getAdaptive().isRequireRetrievalEvidence() &&
                shortlist.stream().allMatch(candidate -> validations.get(queryIndex).get(candidate.getDocument().getMaterialGoodsId()).isHardRejected())) {
                results.set(index, result(MODEL_REVIEW, shortlist, "all_candidates_attribute_conflict", decision.getFeatures(), null));
            } else if (shortlist.size() < 5) {
                results.set(index, result(attributes.isHardRejected() || properties.getAdaptive().isRejectUnsafeModelFallback()
                    ? MODEL_REVIEW : INSUFFICIENT_CANDIDATES,
                    shortlist, "insufficient_candidates", decision.getFeatures(), null));
            } else {
                List<MaterialSearchDocument> documents = new ArrayList<>();
                for (HybridMaterialCandidate candidate : shortlist) { documents.add(candidate.getDocument()); }
                requests.add(new JointMatchRequest("q" + index, searchable.get(i).getOriginalText(), documents));
                hardIndexes.add(i);
            }
        }
        long baselineFastPath = decisions.stream().filter(ConfidenceGate.GateDecision::isEasy).count();
        long insufficient = searchable.size() - baselineFastPath - hardIndexes.size();
        latencyLog.info("stage=adaptive_route count={} mmbertRequested={} baselineFastPath={} insufficient={} policy={}",
            searchable.size(), hardIndexes.size(), baselineFastPath, Math.max(0L, insufficient), gate.getPolicyVersion());
        long jointStarted = System.nanoTime();
        List<JointMatchOutcome> outcomes;
        try {
            JointMatcherClient matcher = client.getIfAvailable();
            outcomes = matcher == null ? Collections.nCopies(requests.size(), JointMatchOutcome.failure("client_unavailable")) :
                (requests.isEmpty() ? Collections.emptyList() : matcher.match(requests));
            if (outcomes.size() != requests.size()) { throw new IllegalArgumentException("Invalid joint batch size"); }
        } catch (RuntimeException error) {
            outcomes = Collections.nCopies(requests.size(), JointMatchOutcome.failure("batch_error"));
        }
        for (int j = 0; j < hardIndexes.size(); j++) {
            int i = hardIndexes.get(j);
            List<HybridMaterialCandidate> shortlist = new ArrayList<>(pools.get(i).subList(0, 5));
            JointMatchOutcome outcome = outcomes.get(j);
            Map<String, Object> trace = decisions.get(i).getFeatures();
            AdaptiveQueryResult output;
            if (!outcome.isSuccess()) {
                boolean conflict = validations.get(i).get(shortlist.get(0).getDocument().getMaterialGoodsId()).isHardRejected();
                output = result(conflict || properties.getAdaptive().isRejectUnsafeModelFallback()
                    ? MODEL_REVIEW : MODEL_UNAVAILABLE, shortlist, outcome.getFailureReason(), trace, null);
            } else if (outcome.isNone()) {
                output = result(MODEL_NONE, shortlist, "model_none", trace, outcome.getProbabilities().get(5));
            } else {
                int winner = outcome.getSelectedIndex();
                HybridMaterialCandidate selected = shortlist.get(winner);
                double probability = outcome.getProbabilities().get(winner);
                double runnerUp = 0;
                for (int k = 0; k < 6; k++) { if (k != winner) { runnerUp = Math.max(runnerUp, outcome.getProbabilities().get(k)); } }
                boolean conflict = validations.get(i).get(selected.getDocument().getMaterialGoodsId()).isHardRejected();
                String observable = observable(selected.getDocument());
                long identical = shortlist.stream().filter(value -> observable(value.getDocument()).equals(observable)).count();
                boolean review = conflict || identical > 1 || probability <= runnerUp || probability < properties.getAdaptive().getMinimumSelectProbability() ||
                    probability - runnerUp < properties.getAdaptive().getMinimumSelectMargin();
                List<HybridMaterialCandidate> ordered = new ArrayList<>();
                for (int k = 0; k < 5; k++) {
                    ordered.add(shortlist.get(k).withRerankerScore(outcome.getProbabilities().get(k), outcome.getProbabilities().get(k)));
                }
                ordered.sort(Comparator.comparingDouble(HybridMaterialCandidate::getScore).reversed());
                output = result(review ? MODEL_REVIEW : MODEL_SELECTED, ordered,
                    conflict ? "selected_attribute_conflict" : identical > 1 ? "identical_candidates" : review ? "low_confidence" : "model_selected",
                    trace, outcome.getProbabilities().get(5));
            }
            results.set(indexes.get(i), output.withBaselineMaterialId(shortlist.get(0).getDocument().getMaterialGoodsId()).withJointOutcome(outcome));
        }
        for (int i = 0; i < results.size(); i++) {
            record(results.get(i), i);
            if (properties.getAdaptive().isHistoryLogEnabled()) {
                try {
                    int searchableIndex = indexes.indexOf(i);
                    historyRecord(companyId, routingKey, i, results.get(i), searchableIndex, searchable,
                        retrieved, pools, validations, decisions, hardIndexes);
                } catch (RuntimeException error) {
                    meters.counter("material_matching.adaptive.history_trace_error").increment();
                }
            }
        }
        meters.timer("material_matching.adaptive.search.latency").record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
        latencyLog.info("stage=adaptive count={} hardCount={} gateMs={} jointMs={} totalMs={}", features.size(), requests.size(),
            TimeUnit.NANOSECONDS.toMillis(jointStarted - gateStarted),
            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - jointStarted), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
        return results;
    }

    private AdaptiveQueryResult result(AdaptiveQueryResult.Decision decision, List<HybridMaterialCandidate> candidates,
        String reason, Map<String, Object> features, Double noneProbability) {
        return new AdaptiveQueryResult(decision, candidates, reason, gate.getPolicyVersion(), features, noneProbability);
    }

    private static String observable(MaterialSearchDocument document) {
        String unit = PythonJointMatcherClient.mainUnit(document);
        return observableText(document.getMaterialGoodsName()) + "|" + observableText(unit == null ? "[missing]" : unit);
    }

    private static String observableText(String value) {
        // Match the serving serializer's NFC/whitespace behavior; conservatively merge case variants.
        return Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFC)
            .toUpperCase(Locale.ROOT).toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
    }

    private void record(AdaptiveQueryResult result, int index) {
        meters.counter("material_matching.adaptive.query", "decision", result.getDecision().name()).increment();
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("requestId", MDC.get("matchRequestId")); event.put("queryIndex", index);
        event.put("decision", result.getDecision()); event.put("reason", result.getReason());
        event.put("gatePolicyVersion", result.getGatePolicyVersion()); event.put("features", result.getFeatures());
        event.put("noneProbability", result.getNoneProbability());
        event.put("modelId", properties.getJointMatcher().getModelId());
        event.put("minimumSelectProbability", properties.getAdaptive().getMinimumSelectProbability());
        event.put("minimumSelectMargin", properties.getAdaptive().getMinimumSelectMargin());
        if (result.getJointOutcome() != null) {
            event.put("jointFailure", result.getJointOutcome().getFailureReason());
            event.put("logits", result.getJointOutcome().getLogits());
            event.put("probabilities", result.getJointOutcome().getProbabilities());
        }
        try { traceLog.info("{}", mapper.writer().without(SerializationFeature.INDENT_OUTPUT).writeValueAsString(event)); }
        catch (JsonProcessingException error) { meters.counter("material_matching.adaptive.trace_error").increment(); }
    }

    /**
     * Opt-in thesis history. This deliberately keeps the complete baseline evidence separate from
     * the latency trace so a later baseline change can be compared with the exact input shortlist.
     */
    private void historyRecord(UUID companyId, String routingKey, int originalIndex, AdaptiveQueryResult result,
        int searchableIndex, List<QueryFeatures> searchable, List<HybridBaselineResult> retrieved,
        List<List<HybridMaterialCandidate>> pools, List<Map<String, AttributeValidationResult>> validations,
        List<ConfidenceGate.GateDecision> decisions, List<Integer> hardIndexes) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("companyId", companyId == null ? null : companyId.toString());
        event.put("routingKey", routingKey);
        event.put("queryIndex", originalIndex);
        event.put("queryId", "q" + originalIndex);
        event.put("queryIndexScope", "deduplicated_query");
        event.put("configuredPhysicalIndex", properties.getPhysicalIndex());
        event.put("readAlias", properties.getReadAlias());
        event.put("gatePolicyVersion", gate.getPolicyVersion());
        event.put("decision", result == null ? null : result.getDecision());
        event.put("reason", result == null ? null : result.getReason());
        event.put("fallback", result != null && result.isFallback());
        event.put("needsLegacyFallback", result != null && result.needsLegacyFallback());
        if (searchableIndex >= 0 && searchableIndex < searchable.size()) {
            QueryFeatures query = searchable.get(searchableIndex);
            event.put("query", querySnapshot(query));
            event.put("sourceId", retrieved.get(searchableIndex).getSourceId());
            List<HybridMaterialCandidate> pool = pools.get(searchableIndex);
            event.put("baselineCandidateCount", pool.size());
            List<HybridMaterialCandidate> rrf = retrieved.get(searchableIndex).getCandidates();
            event.put("rrfTop20BeforeAttributes", candidateSnapshots(rrf.subList(0, Math.min(20, rrf.size())),
                Collections.emptyMap()));
            event.put("baselineTop20", candidateSnapshots(pool.subList(0, Math.min(20, pool.size())),
                validations.get(searchableIndex)));
            event.put("shortlistTop5", candidateSnapshots(pool.subList(0, Math.min(5, pool.size())),
                validations.get(searchableIndex)));
            event.put("retrieval", retrievalSnapshot(retrieved.get(searchableIndex).getBranches()));
            ConfidenceGate.GateDecision gateDecision = decisions.get(searchableIndex);
            Map<String, Object> gateSnapshot = new LinkedHashMap<>();
            gateSnapshot.put("easy", gateDecision.isEasy());
            gateSnapshot.put("reason", gateDecision.getReason());
            gateSnapshot.put("features", gateDecision.getFeatures());
            gateSnapshot.put("mmbertRequested", hardIndexes.contains(searchableIndex));
            event.put("gate", gateSnapshot);
        } else {
            event.put("query", null);
            event.put("baselineCandidateCount", 0);
            event.put("baselineTop20", Collections.emptyList());
            event.put("shortlistTop5", Collections.emptyList());
            event.put("retrieval", Collections.emptyMap());
            event.put("gate", Collections.emptyMap());
        }
        Map<String, Object> outcome = new LinkedHashMap<>();
        outcome.put("modelId", properties.getJointMatcher().getModelId());
        outcome.put("checkpointSha256", properties.getJointMatcher().getCheckpointSha256());
        outcome.put("requested", searchableIndex >= 0 && hardIndexes.contains(searchableIndex));
        outcome.put("baselineMaterialId", result == null ? null : result.getBaselineMaterialId());
        outcome.put("noneProbability", result == null ? null : result.getNoneProbability());
        outcome.put("adaptiveOutputRanking", result == null ? Collections.emptyList() :
            candidateSnapshots(result.getCandidates(), Collections.emptyMap()));
        if (result != null && result.getJointOutcome() != null) {
            JointMatchOutcome joint = result.getJointOutcome();
            outcome.put("failure", joint.getFailureReason());
            outcome.put("completed", joint.isSuccess());
            outcome.put("rawDecision", !joint.isSuccess() ? null : joint.isNone() ? "NONE" : "SELECT");
            outcome.put("selectedIndex", joint.isSuccess() && !joint.isNone() ? joint.getSelectedIndex() : null);
            outcome.put("selectedIndexBase", 0);
            outcome.put("selectedMaterialId", joint.isSuccess() && !joint.isNone()
                ? pools.get(searchableIndex).get(joint.getSelectedIndex()).getDocument().getMaterialGoodsId() : null);
            outcome.put("logits", joint.getLogits());
            outcome.put("probabilities", joint.getProbabilities());
        }
        event.put("model", outcome);
        MatchingHistoryLog.write("ADAPTIVE_QUERY", event);
    }

    private Map<String, Object> querySnapshot(QueryFeatures query) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("originalText", query.getOriginalText());
        result.put("semanticText", query.getSemanticText());
        result.put("lexicalKey", query.getLexicalKey());
        result.put("retrievalText", query.getRetrievalText());
        result.put("tokens", query.getTokens());
        result.put("attributes", attributeSnapshot(query.getAttributes()));
        return result;
    }

    private Map<String, Object> attributeSnapshot(vn.softdreams.materialmatchingservice.query.MaterialAttributes attributes) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("modelCodes", attributes.getModelCodes());
        result.put("colors", attributes.getColors());
        result.put("colorCounts", attributes.getColorCounts());
        result.put("pieceCounts", attributes.getPieceCounts());
        result.put("productFamilies", attributes.getProductFamilies());
        result.put("features", attributes.getFeatures());
        result.put("specifications", attributes.getSpecifications());
        result.put("colorWildcard", attributes.isColorWildcard());
        Map<String, Object> measurements = new LinkedHashMap<>();
        for (vn.softdreams.materialmatchingservice.query.MaterialAttributes.MeasurementKind kind :
            vn.softdreams.materialmatchingservice.query.MaterialAttributes.MeasurementKind.values()) {
            if (!attributes.getMeasurements(kind).isEmpty()) { measurements.put(kind.name(), attributes.getMeasurements(kind)); }
        }
        result.put("measurements", measurements);
        return result;
    }

    private List<Map<String, Object>> candidateSnapshots(List<HybridMaterialCandidate> candidates,
        Map<String, AttributeValidationResult> validations) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            HybridMaterialCandidate candidate = candidates.get(i);
            MaterialSearchDocument document = candidate.getDocument();
            AttributeValidationResult validation = validations.get(document.getMaterialGoodsId());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("rank", i + 1);
            row.put("materialGoodsId", document.getMaterialGoodsId());
            row.put("materialGoodsCode", document.getMaterialGoodsCode());
            row.put("materialGoodsName", document.getMaterialGoodsName());
            row.put("sourceId", document.getSourceId());
            row.put("companyId", document.getCompanyId());
            row.put("embeddingModelId", document.getEmbeddingModelId());
            row.put("unit", PythonJointMatcherClient.mainUnit(document));
            row.put("score", candidate.getScore());
            row.put("exact", candidate.isExact());
            row.put("rrfScore", candidate.getRrfScore());
            row.put("attributePenalty", candidate.getAttributePenalty());
            row.put("lexicalScore", candidate.getLexicalScore());
            row.put("semanticScore", candidate.getSemanticScore());
            row.put("rerankerScore", candidate.getRerankerScore());
            if (validation != null) {
                row.put("hardConflicts", validation.getHardConflicts());
                row.put("softConflicts", validation.getSoftConflicts());
            }
            result.add(row);
        }
        return result;
    }

    private Map<String, Object> retrievalSnapshot(HybridSearchBranches branches) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("semanticAvailable", branches.isSemanticAvailable());
        result.put("lexicalCandidateCount", branches.getLexical().size());
        result.put("semanticCandidateCount", branches.getSemantic().size());
        result.put("lexicalTop20", hitSnapshots(branches.getLexical()));
        result.put("semanticTop20", hitSnapshots(branches.getSemantic()));
        return result;
    }

    private List<Map<String, Object>> hitSnapshots(List<MaterialSearchHit> hits) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (MaterialSearchHit hit : hits.subList(0, Math.min(20, hits.size()))) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("rank", hit.getRank());
            row.put("score", hit.getScore());
            row.put("materialGoodsId", hit.getDocument().getMaterialGoodsId());
            row.put("materialGoodsCode", hit.getDocument().getMaterialGoodsCode());
            row.put("materialGoodsName", hit.getDocument().getMaterialGoodsName());
            result.add(row);
        }
        return result;
    }
}
