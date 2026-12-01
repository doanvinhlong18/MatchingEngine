package vn.softdreams.materialmatchingservice.search.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import vn.softdreams.grpc.materialmatching.MappingFeedbackRequest;
import vn.softdreams.grpc.materialmatching.Top1Rating;
import vn.softdreams.materialmatchingservice.search.MaterialSearchProperties;

class OnlineEvaluationServiceTest {
    @Test
    void adaptiveEvaluationNeedsJointInsteadOfGteAndRecordsNoneAsAbstention() throws Exception {
        searchProperties.getReranker().setEnabled(false);
        searchProperties.getJointMatcher().setEnabled(true);
        searchProperties.getOnlineEvaluation().setTreatmentMode(MaterialSearchProperties.Mode.ADAPTIVE);
        service.validateConfiguration();
        vn.softdreams.materialmatchingservice.search.AdaptiveQueryResult none =
            new vn.softdreams.materialmatchingservice.search.AdaptiveQueryResult(
                vn.softdreams.materialmatchingservice.search.AdaptiveQueryResult.Decision.MODEL_NONE,
                List.of(), "model_none", "exact-only.v1", java.util.Map.of("semanticAvailable", true), 0.92);
        OnlineEvaluationAssignment assignment = new OnlineEvaluationAssignment(true, OnlineEvaluationVariant.TREATMENT, "fixture", "fixture-source");
        service.recordAdaptiveExposure(assignment, OnlineEvaluationVariant.TREATMENT, COMPANY, "user", "query",
            false, null, 100, List.of(), none);
        JsonNode event = objectMapper.readTree(events.get(0));
        assertThat(event.path("outcome").asText()).isEqualTo("ABSTAINED");
        assertThat(event.path("adaptive").path("noneProbability").asDouble()).isEqualTo(0.92);
        assertThat(event.path("rerankerModelRevision").isNull()).isTrue();
        assertThat(event.path("fallbackReason").isNull()).isTrue();
    }
    private static final String COMPANY = "00000000-0000-0000-0000-000000000101";
    private static final String MATERIAL = "00000000-0000-0000-0000-000000000201";
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final List<String> events = new ArrayList<>();
    private MaterialSearchProperties searchProperties;
    private OnlineEvaluationService service;

    @BeforeEach
    void setUp() {
        searchProperties = properties();
        service = service(searchProperties);
        service.validateConfiguration();
    }

    @Test
    void assignmentIsDeterministicStickyAndApproximatelyBalanced() {
        OnlineEvaluationAssignment first = service.assign("eb99-gr1", COMPANY, "invoice-1");
        OnlineEvaluationAssignment second = service.assign("eb99-gr1", COMPANY, "invoice-1");

        assertThat(first.isEligible()).isTrue();
        assertThat(second.getVariant()).isEqualTo(first.getVariant());
        assertThat(second.getAssignmentKeyHash()).isEqualTo(first.getAssignmentKeyHash());

        int treatment = 0;
        for (int i = 0; i < 4000; i++) {
            if (service.assign("eb99-gr1", COMPANY, "invoice-" + i).isTreatment()) { treatment++; }
        }
        assertThat(treatment).isBetween(1800, 2200);
    }

    @Test
    void assignmentHonorsAllowlistKillSwitchAndBoundaries() {
        assertThat(service.assign("eb99-gr1", "another-company", "invoice-1").isEligible()).isFalse();
        assertThat(service.assign("eb99-gr1", COMPANY, "").isEligible()).isFalse();

        searchProperties.getOnlineEvaluation().setTreatmentPercent(0);
        assertThat(service.assign("eb99-gr1", COMPANY, "invoice-1").getVariant())
            .isEqualTo(OnlineEvaluationVariant.CONTROL);
        searchProperties.getOnlineEvaluation().setTreatmentPercent(100);
        assertThat(service.assign("eb99-gr1", COMPANY, "invoice-1").getVariant())
            .isEqualTo(OnlineEvaluationVariant.TREATMENT);

        searchProperties.getOnlineEvaluation().setKillSwitch(true);
        assertThat(service.assign("eb99-gr1", COMPANY, "invoice-1").isEligible()).isFalse();
    }

    @Test
    void enabledExperimentRequiresSecretAndAllowlist() {
        MaterialSearchProperties missingSecret = properties();
        missingSecret.getOnlineEvaluation().setHashKey("");
        assertThatThrownBy(() -> service(missingSecret).validateConfiguration())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("MATERIAL_SEARCH_EVALUATION_HASH_KEY");

        MaterialSearchProperties missingAllowlist = properties();
        missingAllowlist.getOnlineEvaluation().setCompanyAllowlist(List.of());
        assertThatThrownBy(() -> service(missingAllowlist).validateConfiguration())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("allowlist");
    }

    @Test
    void exposureIsPrivacySafeLimitedAndExactIsNotRequired() throws Exception {
        OnlineEvaluationAssignment assignment = new OnlineEvaluationAssignment(true,
            OnlineEvaluationVariant.TREATMENT, "assignment-hash", "eb99-gr1");
        List<OnlineEvaluationCandidate> candidates = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            candidates.add(new OnlineEvaluationCandidate(MATERIAL.substring(0, MATERIAL.length() - 1) + i,
                i + 1, i == 0, 0.8d, 0.7d, 0.6d, 0.05d, 0.9d, 0.85d));
        }

        OnlineEvaluationExposure exposure = service.recordExposure(assignment, OnlineEvaluationVariant.TREATMENT,
            COMPANY, "raw-user-123", "raw normalized query", "HYBRID", true, null, 123L, candidates);

        assertThat(exposure.getExposureId()).isNotBlank();
        assertThat(exposure.isEvaluationRequired()).isFalse();
        assertThat(events).hasSize(1);
        assertThat(events.get(0)).doesNotContain(COMPANY, "raw-user-123", "raw normalized query", MATERIAL);
        JsonNode event = objectMapper.readTree(events.get(0));
        assertThat(event.path("eventType").asText()).isEqualTo("EXPOSURE");
        assertThat(event.path("candidates").size()).isEqualTo(5);
        assertThat(event.path("servedVariant").asText()).isEqualTo("TREATMENT");
        assertThat(event.path("evaluationRequired").asBoolean()).isFalse();
    }

    @Test
    void feedbackUsesStableEventIdAndDerivesRankWithoutRawIdentifiers() throws Exception {
        OnlineEvaluationAssignment assignment = new OnlineEvaluationAssignment(true,
            OnlineEvaluationVariant.CONTROL, "assignment-hash", "eb99-gr1");
        OnlineEvaluationExposure exposure = service.recordExposure(assignment, OnlineEvaluationVariant.CONTROL,
            COMPANY, "user-raw", "query-raw", "LEGACY", false, null, 40L,
            List.of(candidate(MATERIAL, 1), candidate("00000000-0000-0000-0000-000000000202", 2)));

        MappingFeedbackRequest request = MappingFeedbackRequest.newBuilder()
            .setEvaluationExposureId(exposure.getExposureId())
            .setFeedbackEventId("feedback-event-1")
            .setInvoiceId("invoice-raw")
            .setExternalItemId("item-raw")
            .setSelectedMaterialGoodsId(MATERIAL)
            .addPresentedCandidates(MATERIAL)
            .addPresentedCandidates("00000000-0000-0000-0000-000000000202")
            .setTop1Rating(Top1Rating.CORRECT)
            .build();

        searchProperties.getOnlineEvaluation().setKillSwitch(true);
        assertThat(service.recordFeedback(request)).isTrue();
        assertThat(service.recordFeedback(request)).isTrue();
        assertThat(events).hasSize(2);
        assertThat(events.get(1)).doesNotContain("invoice-raw", "item-raw", MATERIAL);
        JsonNode event = objectMapper.readTree(events.get(1));
        assertThat(event.path("eventId").asText()).startsWith("feedback-").doesNotContain("feedback-event-1");
        assertThat(event.path("selectedRank").asInt()).isEqualTo(1);
        assertThat(event.path("selectedInTop5").asBoolean()).isTrue();
        assertThat(event.path("candidateMismatch").asBoolean()).isFalse();

        for (Meter meter : metrics.getMeters()) {
            assertThat(meter.getId().getTags()).allSatisfy(tag ->
                assertThat(tag.getValue()).doesNotContain(COMPANY, "invoice-raw", "item-raw", MATERIAL));
        }
    }

    @Test
    void exposureRemainsOneJsonLineWhenGlobalMapperUsesPrettyPrinting() {
        objectMapper.enable(com.fasterxml.jackson.databind.SerializationFeature.INDENT_OUTPUT);
        OnlineEvaluationAssignment assignment = new OnlineEvaluationAssignment(true, OnlineEvaluationVariant.CONTROL, "fixture", "source");
        service.recordExposure(assignment, OnlineEvaluationVariant.CONTROL, COMPANY, "user", "query", "LEGACY", false,
            null, 1, List.of(candidate(MATERIAL, 1)));
        assertThat(events.get(0)).doesNotContain("\n", "\r");
    }

    private OnlineEvaluationCandidate candidate(String id, int rank) {
        return new OnlineEvaluationCandidate(id, rank, false, 0.7d, null, null, null, null, 0.7d);
    }

    private OnlineEvaluationService service(MaterialSearchProperties properties) {
        return new OnlineEvaluationService(properties, objectMapper, metrics,
            Clock.fixed(Instant.parse("2026-08-25T08:00:00Z"), ZoneOffset.UTC), events::add);
    }

    private MaterialSearchProperties properties() {
        MaterialSearchProperties value = new MaterialSearchProperties();
        value.setEnabled(true);
        value.setPhysicalIndex("material-goods-v1-000002");
        value.getEmbedding().setEnabled(true);
        value.getAttributes().setEnabled(true);
        value.getReranker().setEnabled(true);
        MaterialSearchProperties.OnlineEvaluation online = value.getOnlineEvaluation();
        online.setEnabled(true);
        online.setExperimentId("semantic-online-v1");
        online.setHashSalt("stable-salt");
        online.setHashKey("test-secret-never-log");
        online.setCompanyAllowlist(List.of(COMPANY));
        online.setTreatmentPercent(50);
        return value;
    }
}
