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
            } else if (shortlist.size() < 5) {
                results.set(index, result(attributes.isHardRejected() ? MODEL_REVIEW : INSUFFICIENT_CANDIDATES,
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
                output = result(conflict ? MODEL_REVIEW : MODEL_UNAVAILABLE, shortlist, outcome.getFailureReason(), trace, null);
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
        for (int i = 0; i < results.size(); i++) { record(results.get(i), i); }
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
}
