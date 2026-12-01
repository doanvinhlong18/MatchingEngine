package vn.softdreams.materialmatchingservice.search.evaluation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import javax.annotation.PostConstruct;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import vn.softdreams.grpc.materialmatching.MappingFeedbackRequest;
import vn.softdreams.materialmatchingservice.search.MaterialSearchProperties;
import vn.softdreams.materialmatchingservice.search.AdaptiveQueryResult;

@Service
public class OnlineEvaluationService {
    private static final Logger log = LoggerFactory.getLogger(OnlineEvaluationService.class);
    private static final Logger eventLog = LoggerFactory.getLogger("MATERIAL_SEARCH_EVALUATION");
    private static final int SCHEMA_VERSION = 1;
    private static final int MAX_CANDIDATES = 5;

    private final MaterialSearchProperties searchProperties;
    private final MaterialSearchProperties.OnlineEvaluation properties;
    private final ObjectMapper objectMapper;
    private final MeterRegistry meterRegistry;
    private final Clock clock;
    private final Consumer<String> eventSink;
    private final Cache<String, ExposureContext> exposures;
    private final Cache<String, Boolean> emittedEventIds;

    @Autowired
    public OnlineEvaluationService(MaterialSearchProperties searchProperties, ObjectMapper objectMapper,
        MeterRegistry meterRegistry) {
        this(searchProperties, objectMapper, meterRegistry, Clock.systemUTC(), eventLog::info);
    }

    OnlineEvaluationService(MaterialSearchProperties searchProperties, ObjectMapper objectMapper,
        MeterRegistry meterRegistry, Clock clock, Consumer<String> eventSink) {
        this.searchProperties = searchProperties;
        this.properties = searchProperties.getOnlineEvaluation();
        this.objectMapper = objectMapper;
        this.meterRegistry = meterRegistry;
        this.clock = clock;
        this.eventSink = eventSink;
        this.exposures = CacheBuilder.newBuilder()
            .maximumSize(Math.max(1L, properties.getExposureCacheMaximumSize()))
            .expireAfterWrite(Math.max(1, properties.getRetentionDays()), TimeUnit.DAYS)
            .build();
        this.emittedEventIds = CacheBuilder.newBuilder()
            .maximumSize(Math.max(1L, properties.getExposureCacheMaximumSize() * 2L))
            .expireAfterWrite(Math.max(1, properties.getRetentionDays()), TimeUnit.DAYS)
            .build();
    }

    @PostConstruct
    public void validateConfiguration() {
        if (!isActive()) { return; }
        requireText(properties.getExperimentId(), "experiment-id");
        requireText(properties.getHashSalt(), "hash-salt");
        requireText(properties.getHashKey(), "MATERIAL_SEARCH_EVALUATION_HASH_KEY");
        for (MaterialSearchProperties.Mode mode : new MaterialSearchProperties.Mode[] {properties.getControlMode(), properties.getTreatmentMode()}) {
            if (mode == null || mode == MaterialSearchProperties.Mode.SHADOW) {
                throw new IllegalStateException("Online evaluation requires explicit serving pipelines");
            }
            if (mode != MaterialSearchProperties.Mode.LEGACY && (!searchProperties.isEnabled() ||
                !searchProperties.getEmbedding().isEnabled() || !searchProperties.getAttributes().isEnabled() ||
                (mode == MaterialSearchProperties.Mode.HYBRID && !searchProperties.getReranker().isEnabled()) ||
                (mode == MaterialSearchProperties.Mode.ADAPTIVE && !searchProperties.getJointMatcher().isEnabled()))) {
                throw new IllegalStateException("Online evaluation pipeline dependencies are not enabled");
            }
        }
        if (properties.getCompanyAllowlist() == null || properties.getCompanyAllowlist().stream().noneMatch(this::hasText)) {
            throw new IllegalStateException("Online evaluation requires a non-empty company allowlist");
        }
        if (properties.getTreatmentPercent() < 0 || properties.getTreatmentPercent() > 100) {
            throw new IllegalStateException("Online evaluation treatment-percent must be between 0 and 100");
        }
    }

    public boolean isActive() {
        return properties.isEnabled() && !properties.isKillSwitch();
    }

    public OnlineEvaluationAssignment assign(String sourceId, String companyId, String experimentKey) {
        if (!isActive() || !hasText(sourceId) || !hasText(companyId) || !hasText(experimentKey)) {
            return OnlineEvaluationAssignment.ineligible();
        }
        Set<String> allowed = properties.getCompanyAllowlist().stream()
            .filter(this::hasText)
            .map(value -> value.trim().toLowerCase(Locale.ROOT))
            .collect(Collectors.toSet());
        if (!allowed.contains(companyId.trim().toLowerCase(Locale.ROOT))) {
            return OnlineEvaluationAssignment.ineligible();
        }
        String assignmentKey = properties.getExperimentId() + "|" + sourceId + "|" + companyId + "|" + experimentKey;
        OnlineEvaluationVariant variant = bucket(properties.getHashSalt() + "|" + assignmentKey) < properties.getTreatmentPercent() * 100
            ? OnlineEvaluationVariant.TREATMENT : OnlineEvaluationVariant.CONTROL;
        return new OnlineEvaluationAssignment(true, variant, hash("assignment|" + assignmentKey), sourceId);
    }

    int bucket(String value) {
        byte[] digest = digest(value);
        long unsigned = Integer.toUnsignedLong(ByteBuffer.wrap(digest).getInt());
        return (int) (unsigned % 10_000L);
    }

    public OnlineEvaluationExposure recordExposure(OnlineEvaluationAssignment assignment,
        OnlineEvaluationVariant servedVariant, String companyId, String userId, String normalizedQuery,
        String servedMode, boolean exact, String fallbackReason, long latencyMs,
        List<OnlineEvaluationCandidate> candidates) {
        return recordExposure(assignment, servedVariant, companyId, userId, normalizedQuery, servedMode,
            exact, fallbackReason, latencyMs, candidates, Collections.emptyMap());
    }

    public OnlineEvaluationExposure recordAdaptiveExposure(OnlineEvaluationAssignment assignment,
        OnlineEvaluationVariant servedVariant, String companyId, String userId, String normalizedQuery,
        boolean exact, String fallbackReason, long latencyMs, List<OnlineEvaluationCandidate> candidates,
        AdaptiveQueryResult result) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("decision", result.getDecision().name()); details.put("reason", result.getReason());
        details.put("gatePolicyVersion", result.getGatePolicyVersion());
        details.put("features", result.getFeatures()); details.put("noneProbability", result.getNoneProbability());
        details.put("modelId", searchProperties.getJointMatcher().getModelId());
        details.put("checkpointSha256", searchProperties.getJointMatcher().getCheckpointSha256());
        details.put("abstention", result.isAbstention());
        details.put("minimumSelectProbability", searchProperties.getAdaptive().getMinimumSelectProbability());
        details.put("minimumSelectMargin", searchProperties.getAdaptive().getMinimumSelectMargin());
        if (result.getJointOutcome() != null) {
            details.put("logits", result.getJointOutcome().getLogits());
            details.put("probabilities", result.getJointOutcome().getProbabilities());
            details.put("jointFailure", result.getJointOutcome().getFailureReason());
        }
        return recordExposure(assignment, servedVariant, companyId, userId, normalizedQuery, "ADAPTIVE",
            exact, fallbackReason, latencyMs, candidates, details);
    }

    private OnlineEvaluationExposure recordExposure(OnlineEvaluationAssignment assignment,
        OnlineEvaluationVariant servedVariant, String companyId, String userId, String normalizedQuery,
        String servedMode, boolean exact, String fallbackReason, long latencyMs,
        List<OnlineEvaluationCandidate> candidates, Map<String, Object> adaptive) {
        if (assignment == null || !assignment.isEligible()) { return new OnlineEvaluationExposure("", false); }

        Instant timestamp = clock.instant();
        String exposureId = UUID.randomUUID().toString();
        String eventId = "exposure-" + exposureId;
        List<OnlineEvaluationCandidate> limited = candidates == null ? Collections.emptyList()
            : new ArrayList<>(candidates.subList(0, Math.min(MAX_CANDIDATES, candidates.size())));
        boolean evaluationRequired = !exact && !limited.isEmpty();
        List<String> candidateHashes = limited.stream()
            .map(candidate -> hash("material|" + safe(candidate.getMaterialGoodsId())))
            .collect(Collectors.toList());

        Map<String, Object> event = baseEvent("EXPOSURE", eventId, timestamp);
        event.put("exposureId", exposureId);
        event.put("assignedVariant", assignment.getVariant().name());
        event.put("servedVariant", servedVariant.name());
        event.put("assignmentKeyHash", assignment.getAssignmentKeyHash());
        event.put("companyHash", hashOptional("company|", companyId));
        event.put("userHash", hashOptional("user|", userId));
        event.put("normalizedQueryHash", hashOptional("query|", normalizedQuery));
        event.put("sourceId", assignment.getSourceId());
        event.put("servedMode", servedMode);
        event.put("exact", exact);
        event.put("evaluationRequired", evaluationRequired);
        event.put("fallbackReason", emptyToNull(fallbackReason));
        event.put("latencyMs", Math.max(0L, latencyMs));
        event.put("outcome", limited.isEmpty() ? "NO_RESULT" : "SERVED");
        if (!adaptive.isEmpty()) {
            event.put("adaptive", adaptive);
            if (Boolean.TRUE.equals(adaptive.get("abstention"))) { event.put("outcome", "ABSTAINED"); }
        }
        event.put("indexGeneration", searchProperties.getPhysicalIndex());
        event.put("embeddingModelRevision", searchProperties.getEmbedding().getModelId());
        event.put("rerankerModelRevision", "HYBRID".equals(servedMode) ? searchProperties.getReranker().getModelId() : null);
        event.put("attributeRuleVersion", properties.getAttributeRuleVersion());
        event.put("candidates", candidateEvents(limited));
        if (!emit(event)) { return new OnlineEvaluationExposure("", false); }

        exposures.put(exposureId, new ExposureContext(properties.getExperimentId(), servedVariant,
            assignment.getAssignmentKeyHash(), timestamp, candidateHashes));
        String fallback = servedVariant == OnlineEvaluationVariant.TREATMENT_FALLBACK
            ? safeMetricLabel(fallbackReason) : "none";
        meterRegistry.counter("material_matching.evaluation.exposure", "experiment", properties.getExperimentId(),
            "variant", servedVariant.name(), "outcome", limited.isEmpty() ? "no_result" : "served",
            "fallback", fallback).increment();
        meterRegistry.timer("material_matching.evaluation.search.latency", "experiment", properties.getExperimentId(),
            "variant", servedVariant.name()).record(Math.max(0L, latencyMs), TimeUnit.MILLISECONDS);
        return new OnlineEvaluationExposure(exposureId, evaluationRequired);
    }

    public boolean recordFeedback(MappingFeedbackRequest request) {
        if (request == null || !hasText(request.getEvaluationExposureId()) || !hasText(properties.getHashKey())) {
            return false;
        }
        Instant timestamp = clock.instant();
        ExposureContext context = exposures.getIfPresent(request.getEvaluationExposureId());
        OnlineEvaluationVariant variant = context == null ? OnlineEvaluationVariant.UNKNOWN : context.variant;
        String feedbackIdentity = hasText(request.getFeedbackEventId()) ? request.getFeedbackEventId()
            : request.getEvaluationExposureId() + "|" + request.getInvoiceId() + "|"
                + request.getExternalItemId() + "|" + request.getSelectedMaterialGoodsId() + "|"
                + request.getTop1Rating().name();
        String eventId = "feedback-" + hash("event|" + feedbackIdentity);
        if (emittedEventIds.asMap().putIfAbsent(eventId, Boolean.TRUE) != null) {
            meterRegistry.counter("material_matching.evaluation.feedback", "experiment", properties.getExperimentId(),
                "variant", variant.name(), "rating", request.getTop1Rating().name(),
                "rank_bucket", "unknown", "outcome", "duplicate").increment();
            return true;
        }
        List<String> presentedHashes = request.getPresentedCandidatesList().stream()
            .limit(MAX_CANDIDATES)
            .map(value -> hash("material|" + safe(value)))
            .collect(Collectors.toList());
        String selectedHash = hashOptional("material|", request.getSelectedMaterialGoodsId());
        int rankIndex = request.getPresentedCandidatesList().indexOf(request.getSelectedMaterialGoodsId());
        Integer selectedRank = rankIndex < 0 ? null : rankIndex + 1;
        boolean selectedInTop5 = selectedRank != null && selectedRank <= MAX_CANDIDATES;

        Map<String, Object> event = baseEvent("FEEDBACK", eventId, timestamp);
        event.put("exposureId", request.getEvaluationExposureId());
        event.put("variant", variant.name());
        event.put("assignmentKeyHash", context == null ? null : context.assignmentKeyHash);
        event.put("invoiceHash", hashOptional("invoice|", request.getInvoiceId()));
        event.put("externalItemHash", hashOptional("item|", request.getExternalItemId()));
        event.put("committedAt", timestamp.toString());
        event.put("rating", request.getTop1Rating().name());
        event.put("selectedMaterialHash", selectedHash);
        event.put("selectedRank", selectedRank);
        event.put("selectedInTop5", selectedInTop5);
        event.put("presentedCandidateHashes", presentedHashes);
        event.put("candidateMismatch", context != null && !context.candidateHashes.equals(presentedHashes));
        event.put("decisionLatencyMs", context == null ? null : Math.max(0L, timestamp.toEpochMilli() - context.timestamp.toEpochMilli()));
        if (!emit(event)) {
            emittedEventIds.invalidate(eventId);
            return false;
        }

        meterRegistry.counter("material_matching.evaluation.feedback", "experiment",
            context == null ? properties.getExperimentId() : context.experimentId,
            "variant", variant.name(), "rating", request.getTop1Rating().name(),
            "rank_bucket", rankBucket(selectedRank), "outcome", "confirmed").increment();
        return true;
    }

    public void recordHistoryFailure() {
        meterRegistry.counter("material_matching.evaluation.feedback", "experiment", properties.getExperimentId(),
            "variant", "UNKNOWN", "rating", "UNKNOWN", "rank_bucket", "unknown",
            "outcome", "history_failure").increment();
    }

    private List<Map<String, Object>> candidateEvents(List<OnlineEvaluationCandidate> candidates) {
        List<Map<String, Object>> result = new ArrayList<>(candidates.size());
        for (OnlineEvaluationCandidate candidate : candidates) {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("materialHash", hash("material|" + safe(candidate.getMaterialGoodsId())));
            value.put("rank", candidate.getRank());
            value.put("exact", candidate.isExact());
            value.put("lexicalScore", candidate.getLexicalScore());
            value.put("semanticScore", candidate.getSemanticScore());
            value.put("rrfScore", candidate.getRrfScore());
            value.put("attributePenalty", candidate.getAttributePenalty());
            value.put("rerankerScore", candidate.getRerankerScore());
            value.put("finalScore", candidate.getFinalScore());
            result.add(value);
        }
        return result;
    }

    private Map<String, Object> baseEvent(String type, String eventId, Instant timestamp) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("schemaVersion", SCHEMA_VERSION);
        event.put("eventType", type);
        event.put("eventId", eventId);
        event.put("timestamp", timestamp.toString());
        event.put("experimentId", properties.getExperimentId());
        return event;
    }

    private boolean emit(Map<String, Object> event) {
        try {
            eventSink.accept(objectMapper.writer().without(SerializationFeature.INDENT_OUTPUT).writeValueAsString(event));
            return true;
        } catch (JsonProcessingException error) {
            log.error("Cannot serialize online evaluation event", error);
            meterRegistry.counter("material_matching.evaluation.logging", "outcome", "serialization_error").increment();
            return false;
        } catch (RuntimeException error) {
            log.error("Cannot write online evaluation event", error);
            meterRegistry.counter("material_matching.evaluation.logging", "outcome", "sink_error").increment();
            return false;
        }
    }

    private String hashOptional(String prefix, String value) {
        return hasText(value) ? hash(prefix + value) : null;
    }

    private String hash(String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(properties.getHashKey().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return hex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException error) {
            throw new IllegalStateException("Cannot hash online evaluation identifier", error);
        }
    }

    private byte[] digest(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException error) {
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
    }

    private String hex(byte[] bytes) {
        StringBuilder value = new StringBuilder(bytes.length * 2);
        for (byte item : bytes) { value.append(String.format("%02x", item & 0xff)); }
        return value.toString();
    }

    private String rankBucket(Integer rank) {
        if (rank == null) { return "outside"; }
        if (rank == 1) { return "1"; }
        return rank <= MAX_CANDIDATES ? "2-5" : "outside";
    }

    private String safeMetricLabel(String value) {
        return hasText(value) && value.matches("[a-zA-Z0-9_-]+") ? value : "unknown";
    }

    private void requireText(String value, String name) {
        if (!hasText(value)) { throw new IllegalStateException("Online evaluation requires " + name); }
    }

    private boolean hasText(String value) { return value != null && !value.trim().isEmpty(); }
    private String emptyToNull(String value) { return hasText(value) ? value : null; }
    private String safe(String value) { return value == null ? "" : value; }

    private static class ExposureContext {
        private final String experimentId;
        private final OnlineEvaluationVariant variant;
        private final String assignmentKeyHash;
        private final Instant timestamp;
        private final List<String> candidateHashes;

        private ExposureContext(String experimentId, OnlineEvaluationVariant variant, String assignmentKeyHash,
            Instant timestamp, List<String> candidateHashes) {
            this.experimentId = experimentId;
            this.variant = variant;
            this.assignmentKeyHash = assignmentKeyHash;
            this.timestamp = timestamp;
            this.candidateHashes = candidateHashes;
        }
    }
}
