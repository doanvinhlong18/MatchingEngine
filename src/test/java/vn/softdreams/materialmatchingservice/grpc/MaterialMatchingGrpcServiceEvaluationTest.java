package vn.softdreams.materialmatchingservice.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.grpc.stub.StreamObserver;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import vn.softdreams.grpc.materialmatching.InvoiceMatchingResult;
import vn.softdreams.grpc.materialmatching.MappingFeedbackRequest;
import vn.softdreams.grpc.materialmatching.MappingFeedbackResponse;
import vn.softdreams.grpc.materialmatching.MatchRequest;
import vn.softdreams.grpc.materialmatching.MatchResponse;
import vn.softdreams.grpc.materialmatching.Top1Rating;
import vn.softdreams.materialmatchingservice.config.multirouting.MaterialMatchingDataSourceContextHolder;
import vn.softdreams.materialmatchingservice.domain.Candidate;
import vn.softdreams.materialmatchingservice.domain.MaterialGoodsCandidateRow;
import vn.softdreams.materialmatchingservice.domain.MaterialGoodsMappingHistory;
import vn.softdreams.materialmatchingservice.habit.HabitProperties;
import vn.softdreams.materialmatchingservice.habit.HabitRankingService;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;
import vn.softdreams.materialmatchingservice.query.QueryProcessor;
import vn.softdreams.materialmatchingservice.repository.MaterialGoodsCandidateRepository;
import vn.softdreams.materialmatchingservice.repository.MaterialGoodsMappingHistoryRepository;
import vn.softdreams.materialmatchingservice.retrieval.CandidateUnionService;
import vn.softdreams.materialmatchingservice.search.CdcSourceRegistry;
import vn.softdreams.materialmatchingservice.search.HybridMaterialCandidate;
import vn.softdreams.materialmatchingservice.search.HybridMaterialSearchService;
import vn.softdreams.materialmatchingservice.search.AdaptiveMaterialSearchService;
import vn.softdreams.materialmatchingservice.search.AdaptiveQueryResult;
import vn.softdreams.materialmatchingservice.search.MaterialSearchDocument;
import vn.softdreams.materialmatchingservice.search.MaterialSearchProperties;
import vn.softdreams.materialmatchingservice.search.evaluation.OnlineEvaluationAssignment;
import vn.softdreams.materialmatchingservice.search.evaluation.OnlineEvaluationExposure;
import vn.softdreams.materialmatchingservice.search.evaluation.OnlineEvaluationService;
import vn.softdreams.materialmatchingservice.search.evaluation.OnlineEvaluationVariant;

class MaterialMatchingGrpcServiceEvaluationTest {
    @Test
    void historyRecordsActualLegacyFallbackResultAndDuplicatePositions() throws Exception {
        properties.getAdaptive().setHistoryLogEnabled(true);
        properties.setMode(MaterialSearchProperties.Mode.ADAPTIVE);
        AdaptiveMaterialSearchService adaptive = mock(AdaptiveMaterialSearchService.class);
        when(adaptive.search(any(), anyString(), anyList())).thenReturn(List.of(new AdaptiveQueryResult(
            AdaptiveQueryResult.Decision.NO_CANDIDATES, Collections.emptyList(), "no_candidates", "gate", Collections.emptyMap(), null)));
        ReflectionTestUtils.setField(service, "adaptiveSearchService", adaptive);
        when(evaluation.assign(any(), any(), any())).thenReturn(OnlineEvaluationAssignment.ineligible());
        StreamObserver<MatchResponse> observer = mock(StreamObserver.class);
        try (vn.softdreams.materialmatchingservice.search.HistoryLogCapture capture =
                 new vn.softdreams.materialmatchingservice.search.HistoryLogCapture()) {
            service.match(MatchRequest.newBuilder().setCompanyId(COMPANY.toString()).setUserId("test")
                .addDescriptions("but bi").addDescriptions("but bi").build(), observer);
            List<com.fasterxml.jackson.databind.JsonNode> rows = capture.events("GRPC_RESULT");
            assertThat(rows).hasSize(1);
            assertThat(rows.get(0).path("occurrences").asInt()).isEqualTo(2);
            assertThat(rows.get(0).path("inputPositions").toString()).isEqualTo("[0,1]");
            assertThat(rows.get(0).path("usedLegacy").asBoolean()).isTrue();
            assertThat(rows.get(0).path("fallbackReason").asText()).isEqualTo("no_candidates");
            assertThat(rows.get(0).path("status").asText()).isEqualTo("SUGGESTED");
            verify(observer).onCompleted();
        }
    }

    private static final UUID COMPANY = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID MATERIAL = UUID.fromString("00000000-0000-0000-0000-000000000201");

    private MaterialMatchingGrpcServiceImpl service;
    private MaterialGoodsMappingHistoryRepository historyRepository;
    private MaterialGoodsCandidateRepository candidateRepository;
    private CandidateUnionService candidateUnion;
    private HybridMaterialSearchService hybridSearch;
    private OnlineEvaluationService evaluation;
    private MaterialSearchProperties properties;

    @BeforeEach
    void setUp() {
        service = new MaterialMatchingGrpcServiceImpl();
        historyRepository = mock(MaterialGoodsMappingHistoryRepository.class);
        candidateRepository = mock(MaterialGoodsCandidateRepository.class);
        candidateUnion = mock(CandidateUnionService.class);
        hybridSearch = mock(HybridMaterialSearchService.class);
        evaluation = mock(OnlineEvaluationService.class);
        QueryProcessor queryProcessor = mock(QueryProcessor.class);
        CdcSourceRegistry sourceRegistry = mock(CdcSourceRegistry.class);
        CdcSourceRegistry.Source source = mock(CdcSourceRegistry.Source.class);
        properties = new MaterialSearchProperties();
        properties.setMode(MaterialSearchProperties.Mode.SHADOW);
        when(evaluation.isActive()).thenReturn(true);
        when(hybridSearch.isReady()).thenReturn(true);

        QueryFeatures features = new QueryFeatures("but bi", "but bi", "but bi", "but bi",
            List.of("but", "bi"), Collections.emptyMap());
        when(queryProcessor.process(anyString(), any(UUID.class))).thenReturn(features);
        when(source.getSourceId()).thenReturn("eb99-gr1");
        when(sourceRegistry.findByRoutingKey("133_1")).thenReturn(Optional.of(source));
        when(candidateRepository.findCandidatePool(COMPANY)).thenReturn(List.of(
            new MaterialGoodsCandidateRow(MATERIAL, "BB01", "But bi")));
        when(candidateRepository.resolveUnitRows(anyList())).thenReturn(Collections.emptyList());
        when(candidateUnion.union(any(QueryFeatures.class), anyList())).thenReturn(List.of(
            new Candidate(MATERIAL, "BB01", "But bi", 0.8d, Candidate.Source.FUZZY)));
        when(evaluation.recordExposure(any(OnlineEvaluationAssignment.class), any(OnlineEvaluationVariant.class),
            anyString(), anyString(), anyString(), anyString(), anyBoolean(), nullable(String.class), anyLong(), anyList()))
            .thenReturn(new OnlineEvaluationExposure("exposure-1", true));

        ReflectionTestUtils.setField(service, "mappingHistoryRepository", historyRepository);
        ReflectionTestUtils.setField(service, "queryProcessor", queryProcessor);
        ReflectionTestUtils.setField(service, "materialGoodsCandidateRepository", candidateRepository);
        ReflectionTestUtils.setField(service, "candidateUnionService", candidateUnion);
        ReflectionTestUtils.setField(service, "searchProperties", properties);
        ReflectionTestUtils.setField(service, "hybridSearchService", hybridSearch);
        ReflectionTestUtils.setField(service, "sourceRegistry", sourceRegistry);
        ReflectionTestUtils.setField(service, "onlineEvaluationService", evaluation);
        ReflectionTestUtils.setField(service, "habitProperties", new HabitProperties());
        HabitRankingService habitRankingService = mock(HabitRankingService.class);
        when(habitRankingService.apply(any(), anyString(), any(), any(), any(), anyBoolean()))
            .thenAnswer(invocation -> invocation.getArgument(3));
        ReflectionTestUtils.setField(service, "habitRankingService", habitRankingService);
        MaterialMatchingDataSourceContextHolder.set("133_1");
    }

    @AfterEach
    void tearDown() {
        MaterialMatchingDataSourceContextHolder.clear();
    }

    @Test
    void controlForcesLegacyAndDuplicateDescriptionsReuseExposure() {
        OnlineEvaluationAssignment assignment = new OnlineEvaluationAssignment(true,
            OnlineEvaluationVariant.CONTROL, "assignment", "eb99-gr1");
        when(evaluation.assign("eb99-gr1", COMPANY.toString(), "invoice-1")).thenReturn(assignment);
        CapturingObserver<MatchResponse> observer = new CapturingObserver<>();

        service.match(request("invoice-1", "but bi", "but bi"), observer);

        assertThat(observer.error).isNull();
        InvoiceMatchingResult result = observer.value.getResultsOrThrow("but bi");
        assertThat(result.getEvaluationExposureId()).isEqualTo("exposure-1");
        assertThat(result.getEvaluationRequired()).isTrue();
        verify(hybridSearch, never()).search(any(), any(), anyList());
        verify(evaluation).recordExposure(any(), org.mockito.ArgumentMatchers.eq(OnlineEvaluationVariant.CONTROL),
            anyString(), anyString(), anyString(), org.mockito.ArgumentMatchers.eq("LEGACY"), anyBoolean(),
            nullable(String.class), anyLong(), anyList());
    }

    @Test
    void duplicateDescriptionsOnlyReachHybridOnceAndKeepBothResults() {
        properties.setMode(MaterialSearchProperties.Mode.HYBRID);
        when(evaluation.assign("eb99-gr1", COMPANY.toString(), "dedup"))
            .thenReturn(OnlineEvaluationAssignment.ineligible());
        when(hybridSearch.search(any(), anyString(), anyList())).thenReturn(List.of(
            List.of(hybridCandidate()), Collections.emptyList()));
        CapturingObserver<MatchResponse> observer = new CapturingObserver<>();

        service.match(request("dedup", "but bi", "giay a4", "but bi", "giay a4"), observer);

        assertThat(observer.error).isNull();
        assertThat(observer.value.getResultsCount()).isEqualTo(2);
        assertThat(observer.value.getResultsOrThrow("but bi").getConfidence()).isEqualTo(0.9d);
        assertThat(observer.value.getResultsOrThrow("giay a4").getConfidence()).isEqualTo(0.8d);
        ArgumentCaptor<List<QueryFeatures>> captured = ArgumentCaptor.forClass(List.class);
        verify(hybridSearch).search(org.mockito.ArgumentMatchers.eq(COMPANY), anyString(), captured.capture());
        assertThat(captured.getValue()).hasSize(2);
        verify(candidateRepository).findCandidatePool(COMPANY);
    }

    @Test
    void duplicateDescriptionsReuseTreatmentExposureAfterHybridDeduplication() {
        properties.setMode(MaterialSearchProperties.Mode.LEGACY);
        when(evaluation.assign("eb99-gr1", COMPANY.toString(), "dedup-treatment"))
            .thenReturn(new OnlineEvaluationAssignment(true, OnlineEvaluationVariant.TREATMENT, "assignment", "eb99-gr1"));
        when(hybridSearch.search(any(), anyString(), anyList())).thenReturn(List.of(List.of(hybridCandidate())));
        CapturingObserver<MatchResponse> observer = new CapturingObserver<>();

        service.match(request("dedup-treatment", "but bi", "but bi"), observer);

        assertThat(observer.error).isNull();
        assertThat(observer.value.getResultsOrThrow("but bi").getEvaluationExposureId()).isEqualTo("exposure-1");
        ArgumentCaptor<List<QueryFeatures>> captured = ArgumentCaptor.forClass(List.class);
        verify(hybridSearch).search(org.mockito.ArgumentMatchers.eq(COMPANY), anyString(), captured.capture());
        assertThat(captured.getValue()).hasSize(1);
        verify(evaluation).recordExposure(any(), org.mockito.ArgumentMatchers.eq(OnlineEvaluationVariant.TREATMENT),
            anyString(), anyString(), anyString(), org.mockito.ArgumentMatchers.eq("HYBRID"), anyBoolean(),
            nullable(String.class), anyLong(), anyList());
    }

    @Test
    void treatmentForcesHybridEvenWhenGlobalModeIsLegacy() {
        properties.setMode(MaterialSearchProperties.Mode.LEGACY);
        OnlineEvaluationAssignment assignment = new OnlineEvaluationAssignment(true,
            OnlineEvaluationVariant.TREATMENT, "assignment", "eb99-gr1");
        when(evaluation.assign("eb99-gr1", COMPANY.toString(), "invoice-2")).thenReturn(assignment);
        when(hybridSearch.search(any(), anyString(), anyList())).thenReturn(List.of(List.of(hybridCandidate())));
        CapturingObserver<MatchResponse> observer = new CapturingObserver<>();

        service.match(request("invoice-2", "but bi"), observer);

        assertThat(observer.error).isNull();
        assertThat(observer.value.getResultsOrThrow("but bi").getMatched().getRows(0).getMaterialGoodsId())
            .isEqualTo(MATERIAL.toString());
        verify(candidateRepository, never()).findCandidatePool(any());
        verify(evaluation).recordExposure(any(), org.mockito.ArgumentMatchers.eq(OnlineEvaluationVariant.TREATMENT),
            anyString(), anyString(), anyString(), org.mockito.ArgumentMatchers.eq("HYBRID"), anyBoolean(),
            nullable(String.class), anyLong(), anyList());
    }

    @Test
    void treatmentFailureServesLegacyAndKeepsFallbackLabel() {
        OnlineEvaluationAssignment assignment = new OnlineEvaluationAssignment(true,
            OnlineEvaluationVariant.TREATMENT, "assignment", "eb99-gr1");
        when(evaluation.assign("eb99-gr1", COMPANY.toString(), "invoice-3")).thenReturn(assignment);
        when(hybridSearch.search(any(), anyString(), anyList()))
            .thenThrow(new HybridMaterialSearchService.SearchUnavailableException("not ready"));
        CapturingObserver<MatchResponse> observer = new CapturingObserver<>();

        service.match(request("invoice-3", "but bi"), observer);

        assertThat(observer.error).isNull();
        verify(evaluation).recordExposure(any(),
            org.mockito.ArgumentMatchers.eq(OnlineEvaluationVariant.TREATMENT_FALLBACK), anyString(), anyString(),
            anyString(), org.mockito.ArgumentMatchers.eq("LEGACY"), anyBoolean(),
            org.mockito.ArgumentMatchers.eq("index_not_ready"), anyLong(), anyList());
    }

    @Test
    void hybridFallsBackOnlyForQueryWithoutCandidates() {
        properties.setMode(MaterialSearchProperties.Mode.HYBRID);
        when(evaluation.assign("eb99-gr1", COMPANY.toString(), "invoice-partial"))
            .thenReturn(OnlineEvaluationAssignment.ineligible());
        when(hybridSearch.search(any(), anyString(), anyList())).thenReturn(List.of(
            List.of(hybridCandidate()), Collections.emptyList()));
        CapturingObserver<MatchResponse> observer = new CapturingObserver<>();

        service.match(request("invoice-partial", "but bi", "giay a4"), observer);

        assertThat(observer.error).isNull();
        assertThat(observer.value.getResultsOrThrow("but bi").getConfidence()).isEqualTo(0.9d);
        assertThat(observer.value.getResultsOrThrow("giay a4").getConfidence()).isEqualTo(0.8d);
        verify(candidateRepository).findCandidatePool(COMPANY);
    }

    @Test
    void readinessCheckFailureDoesNotBreakNormalSearch() {
        properties.setMode(MaterialSearchProperties.Mode.LEGACY);
        OnlineEvaluationAssignment assignment = new OnlineEvaluationAssignment(true,
            OnlineEvaluationVariant.TREATMENT, "assignment", "eb99-gr1");
        when(evaluation.assign("eb99-gr1", COMPANY.toString(), "invoice-4")).thenReturn(assignment);
        when(hybridSearch.isReady()).thenThrow(new IllegalStateException("elasticsearch unavailable"));
        CapturingObserver<MatchResponse> observer = new CapturingObserver<>();

        service.match(request("invoice-4", "but bi"), observer);

        assertThat(observer.error).isNull();
        assertThat(observer.value.getResultsOrThrow("but bi").getEvaluationExposureId()).isEmpty();
        verify(evaluation, never()).recordExposure(any(), any(), anyString(), anyString(), anyString(), anyString(),
            anyBoolean(), nullable(String.class), anyLong(), anyList());
    }

    @Test
    void feedbackNeverMarksTop1AsAutoMatched() {
        when(evaluation.recordFeedback(any())).thenReturn(false);
        CapturingObserver<MappingFeedbackResponse> observer = new CapturingObserver<>();
        MappingFeedbackRequest request = MappingFeedbackRequest.newBuilder()
            .setCompanyId(COMPANY.toString())
            .setInvoiceId("invoice")
            .setExternalItemId("item")
            .setRawInput("but bi")
            .setSelectedMaterialGoodsId(MATERIAL.toString())
            .addPresentedCandidates(MATERIAL.toString())
            .setTop1Rating(Top1Rating.CORRECT)
            .build();

        service.submitFeedback(request, observer);

        ArgumentCaptor<MaterialGoodsMappingHistory> saved = ArgumentCaptor.forClass(MaterialGoodsMappingHistory.class);
        verify(historyRepository).save(saved.capture());
        assertThat(saved.getValue().getWasTop1()).isTrue();
        assertThat(saved.getValue().getWasAutoMatched()).isFalse();
        assertThat(observer.value.getSuccess()).isTrue();
    }

    @Test
    void beOwnedHistoryNeverDuplicatesFeedbackEvenWithoutExposure() {
        ((HabitProperties) ReflectionTestUtils.getField(service, "habitProperties")).setFeedbackSourceBe(true);
        CapturingObserver<MappingFeedbackResponse> observer = new CapturingObserver<>();

        service.submitFeedback(MappingFeedbackRequest.newBuilder()
            .setCompanyId(COMPANY.toString()).setSelectedMaterialGoodsId(MATERIAL.toString()).build(), observer);

        assertThat(observer.error).isNull();
        assertThat(observer.value.getSuccess()).isFalse();
        verify(historyRepository, never()).save(any());
    }

    @Test
    void evaluationSurvivesMappingHistoryFailureAfterCommit() {
        when(evaluation.recordFeedback(any())).thenReturn(true);
        when(historyRepository.save(any())).thenThrow(new IllegalStateException("history unavailable"));
        CapturingObserver<MappingFeedbackResponse> observer = new CapturingObserver<>();

        service.submitFeedback(MappingFeedbackRequest.newBuilder()
            .setCompanyId(COMPANY.toString())
            .setEvaluationExposureId("exposure-1")
            .setFeedbackEventId("feedback-1")
            .setTop1Rating(Top1Rating.INCORRECT)
            .build(), observer);

        assertThat(observer.error).isNull();
        assertThat(observer.value.getSuccess()).isTrue();
        verify(evaluation).recordHistoryFailure();
    }

    @Test
    void additiveFieldsRemainOptionalForOldClients() throws Exception {
        MatchRequest oldRequest = MatchRequest.parseFrom(MatchRequest.newBuilder()
            .setCompanyId(COMPANY.toString()).addDescriptions("but bi").build().toByteArray());
        MappingFeedbackRequest oldFeedback = MappingFeedbackRequest.parseFrom(MappingFeedbackRequest.newBuilder()
            .setCompanyId(COMPANY.toString()).build().toByteArray());

        assertThat(oldRequest.getExperimentKey()).isEmpty();
        assertThat(oldFeedback.getEvaluationExposureId()).isEmpty();
        assertThat(oldFeedback.getFeedbackEventId()).isEmpty();
        assertThat(oldFeedback.getTop1Rating()).isEqualTo(Top1Rating.TOP1_RATING_UNSPECIFIED);
    }

    @Test
    void adaptiveNoneAndReviewNeverFallBackToLegacyOrHabitMatch() {
        properties.setMode(MaterialSearchProperties.Mode.ADAPTIVE);
        when(evaluation.assign(anyString(), anyString(), anyString())).thenReturn(OnlineEvaluationAssignment.ineligible());
        AdaptiveMaterialSearchService adaptive = mock(AdaptiveMaterialSearchService.class);
        ReflectionTestUtils.setField(service, "adaptiveSearchService", adaptive);
        when(adaptive.search(any(), anyString(), anyList())).thenReturn(List.of(
            new AdaptiveQueryResult(AdaptiveQueryResult.Decision.MODEL_NONE, List.of(hybridCandidate()), "model_none", "test", Collections.emptyMap(), 0.9d),
            new AdaptiveQueryResult(AdaptiveQueryResult.Decision.MODEL_REVIEW, List.of(hybridCandidate()), "low_confidence", "test", Collections.emptyMap(), 0.2d)));
        CapturingObserver<MatchResponse> observer = new CapturingObserver<>();
        service.match(request("", "none", "review"), observer);
        assertThat(observer.error).isNull();
        assertThat(observer.value.getResultsOrThrow("none").getStatus()).isEqualTo("UNMATCHED");
        assertThat(observer.value.getResultsOrThrow("review").hasMatched()).isFalse();
        verify(candidateRepository, never()).findCandidatePool(any());
        verify(candidateUnion, never()).union(any(), anyList());
        verify(hybridSearch, never()).search(any(), anyString(), anyList());
    }

    @Test
    void adaptiveExperimentUsesItsPipelineAndKeepsAbstentionAsTreatment() {
        properties.getOnlineEvaluation().setTreatmentMode(MaterialSearchProperties.Mode.ADAPTIVE);
        when(evaluation.assign(anyString(), anyString(), anyString())).thenReturn(
            new OnlineEvaluationAssignment(true, OnlineEvaluationVariant.TREATMENT, "assignment", "eb99-gr1"));
        AdaptiveMaterialSearchService adaptive = mock(AdaptiveMaterialSearchService.class);
        ReflectionTestUtils.setField(service, "adaptiveSearchService", adaptive);
        AdaptiveQueryResult none = new AdaptiveQueryResult(AdaptiveQueryResult.Decision.MODEL_NONE,
            List.of(hybridCandidate()), "model_none", "test", Collections.emptyMap(), 0.9d);
        when(adaptive.search(any(), anyString(), anyList())).thenReturn(List.of(none));
        when(evaluation.recordAdaptiveExposure(any(), any(), anyString(), anyString(), anyString(), anyBoolean(),
            nullable(String.class), anyLong(), anyList(), any())).thenReturn(new OnlineEvaluationExposure("adaptive-exposure", false));
        CapturingObserver<MatchResponse> observer = new CapturingObserver<>();
        service.match(request("invoice-1", "none"), observer);
        assertThat(observer.error).isNull();
        assertThat(observer.value.getResultsOrThrow("none").hasMatched()).isFalse();
        verify(evaluation).recordAdaptiveExposure(any(), org.mockito.ArgumentMatchers.eq(OnlineEvaluationVariant.TREATMENT),
            anyString(), anyString(), anyString(), org.mockito.ArgumentMatchers.eq(false), org.mockito.ArgumentMatchers.isNull(),
            anyLong(), org.mockito.ArgumentMatchers.eq(Collections.emptyList()), org.mockito.ArgumentMatchers.eq(none));
    }

    private MatchRequest request(String experimentKey, String... descriptions) {
        return MatchRequest.newBuilder()
            .setCompanyId(COMPANY.toString())
            .setUserId("user")
            .setExperimentKey(experimentKey)
            .addAllDescriptions(List.of(descriptions))
            .build();
    }

    private HybridMaterialCandidate hybridCandidate() {
        MaterialSearchDocument document = new MaterialSearchDocument();
        document.setMaterialGoodsId(MATERIAL.toString());
        document.setMaterialGoodsCode("BB01");
        document.setMaterialGoodsName("But bi");
        return new HybridMaterialCandidate(document, 0.9d, false, 0.8d, 0.7d, 0.05d, 1.2d, 0.9d);
    }

    private static class CapturingObserver<T> implements StreamObserver<T> {
        private T value;
        private Throwable error;

        @Override
        public void onNext(T value) { this.value = value; }
        @Override
        public void onError(Throwable throwable) { this.error = throwable; }
        @Override
        public void onCompleted() {}
    }
}
