package vn.softdreams.materialmatchingservice.grpc;

import core.eb.model.dto.MaterialGoodsDTO;
import io.grpc.stub.StreamObserver;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.UUID;
import java.util.stream.Collectors;
import net.devh.boot.grpc.server.service.GrpcService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import vn.softdreams.grpc.materialmatching.InvoiceMatchingResult;
import vn.softdreams.grpc.materialmatching.MappingFeedbackRequest;
import vn.softdreams.grpc.materialmatching.MappingFeedbackResponse;
import vn.softdreams.grpc.materialmatching.MatchRequest;
import vn.softdreams.grpc.materialmatching.MatchResponse;
import vn.softdreams.grpc.materialmatching.MatchedMaterialGoods;
import vn.softdreams.grpc.materialmatching.MaterialGoodsRow;
import vn.softdreams.grpc.materialmatching.MaterialMatchingServiceGrpc;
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
import vn.softdreams.materialmatchingservice.config.multirouting.MaterialMatchingDataSourceContextHolder;
import vn.softdreams.materialmatchingservice.search.HybridMaterialCandidate;
import vn.softdreams.materialmatchingservice.search.HybridMaterialSearchService;
import vn.softdreams.materialmatchingservice.search.AdaptiveMaterialSearchService;
import vn.softdreams.materialmatchingservice.search.AdaptiveQueryResult;
import vn.softdreams.materialmatchingservice.search.CdcSourceRegistry;
import vn.softdreams.materialmatchingservice.search.MaterialSearchDocument;
import vn.softdreams.materialmatchingservice.search.MaterialSearchProperties;
import vn.softdreams.materialmatchingservice.search.MatchingHistoryLog;
import vn.softdreams.materialmatchingservice.search.MaterialSearchUnit;
import vn.softdreams.materialmatchingservice.search.evaluation.OnlineEvaluationAssignment;
import vn.softdreams.materialmatchingservice.search.evaluation.OnlineEvaluationCandidate;
import vn.softdreams.materialmatchingservice.search.evaluation.OnlineEvaluationExposure;
import vn.softdreams.materialmatchingservice.search.evaluation.OnlineEvaluationService;
import vn.softdreams.materialmatchingservice.search.evaluation.OnlineEvaluationVariant;

/**
 * Phase 1: {@link #match} now runs real lexical retrieval (Exact/TokenSet/Fuzzy, muc 12.2-12.4)
 * over a per-company SQL Server candidate pool - thuan Java, KHONG dung Elasticsearch (chua ton
 * tai toi Phase 2). Moi vat tu active deu duoc cham diem, Top-1 luon duoc tra ve de auto-fill va
 * phan con lai cua Top-K duoc tra ve de user chon lai. {@link
 * #submitFeedback} van ghi that vao MaterialGoodsMappingHistory nhu Phase 0, nay tinh them
 * selectedRank/wasTop1/wasAutoMatched tu presentedCandidates thay vi hardcode.
 */
@GrpcService
public class MaterialMatchingGrpcServiceImpl extends MaterialMatchingServiceGrpc.MaterialMatchingServiceImplBase {

    private static final Logger log = LoggerFactory.getLogger(MaterialMatchingGrpcServiceImpl.class);
    private static final Logger latencyLog = LoggerFactory.getLogger("MATERIAL_MATCH_LATENCY");

    private static final InvoiceMatchingResult UNMATCHED = InvoiceMatchingResult.newBuilder().setStatus("UNMATCHED").setConfidence(0).build();

    @Autowired
    private MaterialGoodsMappingHistoryRepository mappingHistoryRepository;

    @Autowired
    private QueryProcessor queryProcessor;

    @Autowired
    private MaterialGoodsCandidateRepository materialGoodsCandidateRepository;

    @Autowired
    private CandidateUnionService candidateUnionService;

    @Autowired
    private MaterialSearchProperties searchProperties;

    @Autowired(required = false)
    private HybridMaterialSearchService hybridSearchService;

    @Autowired(required = false)
    private AdaptiveMaterialSearchService adaptiveSearchService;

    @Autowired
    private CdcSourceRegistry sourceRegistry;

    @Autowired
    private OnlineEvaluationService onlineEvaluationService;

    @Autowired
    private HabitRankingService habitRankingService;

    @Autowired
    private HabitProperties habitProperties;

    @Override
    public void match(MatchRequest request, StreamObserver<MatchResponse> responseObserver) {
        Instant start = Instant.now();
        long started = System.nanoTime();
        long preprocessMs = -1, hybridMs = -1, poolMs = -1, resultsMs = -1;
        List<String> descriptions = new ArrayList<>(new LinkedHashSet<>(request.getDescriptionsList()));
        int poolSize = 0, uniqueCount = descriptions.size();
        String mode = "UNKNOWN", hybridFallback = "none", outcome = "error";
        String previousRequestId = MDC.get("matchRequestId");
        MDC.put("matchRequestId", UUID.randomUUID().toString());
        log.info("[gRPC<-mono] match | count={}", request.getDescriptionsCount());
        try {
            UUID companyId = request.getCompanyId().isEmpty() ? null : UUID.fromString(request.getCompanyId());
            String sourceId = sourceRegistry.findByRoutingKey(MaterialMatchingDataSourceContextHolder.get())
                .map(CdcSourceRegistry.Source::getSourceId).orElse(null);
            OnlineEvaluationAssignment assignment = onlineEvaluationService.assign(sourceId, request.getCompanyId(),
                request.getExperimentKey());
            boolean evaluationReady = !assignment.isEligible() ||
                isHybridReadyForEvaluation();
            if (!evaluationReady) {
                assignment = OnlineEvaluationAssignment.ineligible();
                log.warn("Online evaluation is enabled but hybrid read alias is not READY; request is not assigned");
            }
            List<QueryFeatures> features = new ArrayList<>(descriptions.size());
            for (String description : descriptions) {
                features.add(description == null || description.isEmpty() ? null : queryProcessor.process(description, companyId));
            }
            preprocessMs = elapsedMs(started);
            MaterialSearchProperties.Mode selectedMode = assignment.isEligible()
                ? (assignment.isTreatment() ? searchProperties.getOnlineEvaluation().getTreatmentMode()
                    : searchProperties.getOnlineEvaluation().getControlMode()) : searchProperties.getMode();
            long hybridStarted = System.nanoTime();
            HybridAttempt hybridAttempt = selectedMode == MaterialSearchProperties.Mode.ADAPTIVE
                ? tryAdaptive(companyId, features)
                : tryHybrid(companyId, features, selectedMode != MaterialSearchProperties.Mode.LEGACY);
            hybridMs = elapsedMs(hybridStarted);
            hybridFallback = hybridAttempt.failureReason == null ? "none" : hybridAttempt.failureReason;
            boolean serveHybridWhenAvailable = hybridAttempt.candidates != null &&
                selectedMode != MaterialSearchProperties.Mode.LEGACY && selectedMode != MaterialSearchProperties.Mode.SHADOW;
            long emptyHybridQueries = 0L;
            if (serveHybridWhenAvailable) {
                for (int i = 0; i < features.size(); i++) {
                    if (features.get(i) != null && (hybridAttempt.adaptive != null
                        ? hybridAttempt.adaptive.get(i).needsLegacyFallback() : hybridAttempt.candidates.get(i).isEmpty())) {
                        emptyHybridQueries++;
                    }
                }
            }
            if (emptyHybridQueries > 0L) {
                log.warn("Hybrid returned no candidates for {} query(s); falling back only those queries to legacy",
                    emptyHybridQueries);
            }
            boolean needsLegacyPool = !serveHybridWhenAvailable || emptyHybridQueries > 0L;
            mode = serveHybridWhenAvailable ? selectedMode.name() + (needsLegacyPool ? "_WITH_FALLBACK" : "") : "LEGACY";
            long poolStarted = System.nanoTime();
            List<MaterialGoodsCandidateRow> pool = !needsLegacyPool ? Collections.emptyList() :
                (companyId != null ? materialGoodsCandidateRepository.findCandidatePool(companyId) : Collections.emptyList());
            poolMs = elapsedMs(poolStarted);
            poolSize = pool.size();
            long resultsStarted = System.nanoTime();
            MatchResponse.Builder builder = MatchResponse.newBuilder();
            Map<String, QueryFeatures> featureMap = new LinkedHashMap<>();
            java.util.Set<String> exactTop1 = new java.util.HashSet<>();
            for (int i = 0; i < descriptions.size(); i++) {
                String description = descriptions.get(i);
                AdaptiveQueryResult adaptive = hybridAttempt.adaptive == null ? null : hybridAttempt.adaptive.get(i);
                boolean rowUsesHybrid = serveHybridWhenAvailable && (adaptive != null
                    ? !adaptive.needsLegacyFallback() : !hybridAttempt.candidates.get(i).isEmpty());
                SearchResult searchResult = rowUsesHybrid
                    ? (adaptive == null ? matchHybrid(hybridAttempt.candidates.get(i)) : matchAdaptive(adaptive))
                    : matchLegacy(features.get(i), pool);
                featureMap.put(description, features.get(i));
                if (searchResult.exactTop1) { exactTop1.add(description); }
                if (rowUsesHybrid && adaptive != null && adaptive.protectsFromHabit()) { exactTop1.add(description); }
                if (assignment.isEligible()) {
                    String fallbackReason = selectedMode == MaterialSearchProperties.Mode.LEGACY ? null : !rowUsesHybrid
                        ? (hybridAttempt.failureReason == null ? "no_candidates" : hybridAttempt.failureReason)
                        : adaptive != null && adaptive.isFallback() ? adaptive.getReason() : null;
                    OnlineEvaluationVariant servedVariant = assignment.isTreatment()
                        ? (fallbackReason == null ? OnlineEvaluationVariant.TREATMENT : OnlineEvaluationVariant.TREATMENT_FALLBACK)
                        : OnlineEvaluationVariant.CONTROL;
                    QueryFeatures feature = features.get(i);
                    OnlineEvaluationExposure exposure = adaptive != null && rowUsesHybrid
                        ? onlineEvaluationService.recordAdaptiveExposure(assignment, servedVariant,
                            request.getCompanyId(), request.getUserId(), feature == null ? null : feature.getLexicalKey(),
                            searchResult.exactTop1, fallbackReason, Duration.between(start, Instant.now()).toMillis(),
                            searchResult.candidates, adaptive)
                        : onlineEvaluationService.recordExposure(assignment, servedVariant,
                        request.getCompanyId(), request.getUserId(), feature == null ? null : feature.getLexicalKey(),
                        rowUsesHybrid ? "HYBRID" : "LEGACY", searchResult.exactTop1, fallbackReason,
                        Duration.between(start, Instant.now()).toMillis(), searchResult.candidates);
                    searchResult = searchResult.withEvaluation(exposure);
                }
                builder.putResults(description, searchResult.result);
                if (!assignment.isEligible() && searchProperties.getMode() == MaterialSearchProperties.Mode.SHADOW &&
                    hybridAttempt.candidates != null && features.get(i) != null) {
                    logShadow(description, searchResult.result, hybridAttempt.candidates.get(i));
                }
            }

            builder.putAllResults(habitRankingService.apply(companyId, request.getUserId(), featureMap,
                builder.getResultsMap(), exactTop1, !assignment.isEligible()));

            resultsMs = elapsedMs(resultsStarted);
            log.info("[gRPC OK] match | {}ms | resultCount={}", Duration.between(start, Instant.now()).toMillis(), request.getDescriptionsCount());
            responseObserver.onNext(builder.build());
            responseObserver.onCompleted();
            outcome = "ok";
            if (searchProperties.getAdaptive().isHistoryLogEnabled()) {
                recordMatchingHistory(request, descriptions, builder.build(), hybridAttempt, mode, sourceId,
                    poolSize, elapsedMs(started));
            }
        } catch (Exception e) {
            log.error("[gRPC FAIL] match | {}ms | error={}", Duration.between(start, Instant.now()).toMillis(), e.getMessage(), e);
            if (searchProperties.getAdaptive().isHistoryLogEnabled()) {
                try {
                    for (int i = 0; i < descriptions.size(); i++) {
                        MatchingHistoryLog.write("GRPC_ERROR", Map.of("companyId", request.getCompanyId(),
                            "queryIndex", i, "queryId", "q" + i, "queryIndexScope", "deduplicated_query",
                            "queryText", descriptions.get(i), "errorType", e.getClass().getSimpleName(),
                            "requestElapsedMs", elapsedMs(started)));
                    }
                } catch (RuntimeException historyError) { log.warn("Could not record matching error history"); }
            }
            responseObserver.onError(e);
        } finally {
            latencyLog.info("stage=grpc outcome={} mode={} count={} unique={} preprocessMs={} hybridMs={} poolMs={} poolSize={} resultsMs={} fallback={} totalMs={}",
                outcome, mode, request.getDescriptionsCount(), uniqueCount, preprocessMs, hybridMs, poolMs, poolSize,
                resultsMs, hybridFallback, elapsedMs(started));
            if (previousRequestId == null) { MDC.remove("matchRequestId"); }
            else { MDC.put("matchRequestId", previousRequestId); }
        }
    }

    private static long elapsedMs(long started) {
        return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }

    private void recordMatchingHistory(MatchRequest request, List<String> queries, MatchResponse response,
        HybridAttempt attempt, String mode, String sourceId, int legacyPoolSize, long elapsed) {
        try {
            for (int i = 0; i < queries.size(); i++) {
                String query = queries.get(i);
                InvoiceMatchingResult returned = response.getResultsOrThrow(query);
                AdaptiveQueryResult adaptive = attempt.adaptive == null ? null : attempt.adaptive.get(i);
                List<Integer> positions = new ArrayList<>();
                for (int p = 0; p < request.getDescriptionsCount(); p++) {
                    if (query.equals(request.getDescriptions(p))) { positions.add(p); }
                }
                Map<String, Object> event = new LinkedHashMap<>();
                event.put("companyId", request.getCompanyId()); event.put("sourceId", sourceId);
                event.put("routingKey", MaterialMatchingDataSourceContextHolder.get());
                event.put("queryIndex", i); event.put("queryId", "q" + i);
                event.put("queryIndexScope", "deduplicated_query"); event.put("queryText", query);
                event.put("inputPositions", positions); event.put("occurrences", positions.size());
                event.put("processingMode", mode); event.put("legacyPoolSize", legacyPoolSize);
                event.put("requestElapsedMs", elapsed);
                event.put("requestInputCount", request.getDescriptionsCount()); event.put("requestUniqueCount", queries.size());
                event.put("adaptiveDecision", adaptive == null ? null : adaptive.getDecision());
                event.put("fallback", attempt.failureReason != null || (adaptive != null && adaptive.isFallback()));
                event.put("fallbackReason", attempt.failureReason != null ? attempt.failureReason :
                    adaptive != null && adaptive.isFallback() ? adaptive.getReason() : null);
                event.put("usedLegacy", "LEGACY".equals(mode) || (adaptive != null && adaptive.needsLegacyFallback()));
                event.put("status", returned.getStatus()); event.put("confidence", returned.getConfidence());
                event.put("matched", returned.hasMatched() ? historyCandidate(returned.getMatched()) : null);
                List<Map<String, Object>> candidates = new ArrayList<>();
                for (MatchedMaterialGoods candidate : returned.getCandidatesList()) { candidates.add(historyCandidate(candidate)); }
                event.put("candidates", candidates);
                MatchingHistoryLog.write("GRPC_RESULT", event);
            }
        } catch (RuntimeException error) { log.warn("Could not record matching result history"); }
    }

    private Map<String, Object> historyCandidate(MatchedMaterialGoods candidate) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("score", candidate.getScore());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (MaterialGoodsRow row : candidate.getRowsList()) {
            rows.add(Map.of("materialGoodsId", row.getMaterialGoodsId(), "materialGoodsCode", row.getMaterialGoodsCode(),
                "materialGoodsName", row.getMaterialGoodsName(), "unitName", row.getUnitName()));
        }
        result.put("rows", rows);
        return result;
    }

    private HybridAttempt tryHybrid(UUID companyId, List<QueryFeatures> features, boolean requested) {
        if (!requested) { return HybridAttempt.failure("not_requested"); }
        if (hybridSearchService == null) { return HybridAttempt.failure("service_unavailable"); }
        if (companyId == null) { return HybridAttempt.failure("missing_company"); }
        if (features.isEmpty()) { return HybridAttempt.failure("empty_request"); }
        if (features.stream().allMatch(feature -> feature == null)) {
            return HybridAttempt.failure("empty_query");
        }
        List<QueryFeatures> searchable = new ArrayList<>(features.size());
        for (QueryFeatures feature : features) {
            searchable.add(feature == null ? new QueryFeatures("", "", "", "", Collections.emptyList(), Collections.emptyMap()) : feature);
        }
        try {
            List<List<HybridMaterialCandidate>> result = hybridSearchService.search(companyId,
                MaterialMatchingDataSourceContextHolder.get(), searchable);
            return HybridAttempt.success(result);
        } catch (HybridMaterialSearchService.SearchUnavailableException error) {
            log.warn("Hybrid search is not ready; falling back the full request to legacy: {}", error.getMessage());
            return HybridAttempt.failure("index_not_ready");
        } catch (RuntimeException error) {
            log.warn("Hybrid search unavailable; falling back the full request to legacy: {}", error.getMessage());
            return HybridAttempt.failure("hybrid_error");
        }
    }

    private boolean isHybridReadyForEvaluation() {
        if (hybridSearchService == null) { return false; }
        try {
            return hybridSearchService.isReady();
        } catch (RuntimeException error) {
            log.warn("Cannot check hybrid readiness for online evaluation: {}", error.getMessage());
            return false;
        }
    }

    private HybridAttempt tryAdaptive(UUID companyId, List<QueryFeatures> features) {
        if (adaptiveSearchService == null) { return HybridAttempt.failure("adaptive_unavailable"); }
        if (companyId == null || features.isEmpty()) { return HybridAttempt.failure("empty_request"); }
        try {
            return HybridAttempt.adaptiveSuccess(adaptiveSearchService.search(companyId,
                MaterialMatchingDataSourceContextHolder.get(), features));
        } catch (RuntimeException error) {
            log.warn("Adaptive retrieval unavailable; falling back to legacy");
            return HybridAttempt.failure("adaptive_search_error");
        }
    }

    private SearchResult matchAdaptive(AdaptiveQueryResult adaptive) {
        if (adaptive.isAbstention() || adaptive.getCandidates().isEmpty()) { return SearchResult.unmatched(); }
        SearchResult result = matchHybrid(adaptive.getCandidates());
        return new SearchResult(result.result,
            adaptive.getDecision() == AdaptiveQueryResult.Decision.BASELINE_SELECTED && result.exactTop1, result.candidates);
    }

    private SearchResult matchLegacy(QueryFeatures features, List<MaterialGoodsCandidateRow> pool) {
        if (features == null || pool.isEmpty()) {
            return SearchResult.unmatched();
        }
        List<Candidate> candidates = candidateUnionService.union(features, pool);
        if (candidates.isEmpty()) {
            return SearchResult.unmatched();
        }

        Candidate top1 = candidates.get(0);
        List<UUID> shortlistIds = candidates.stream().map(Candidate::getMaterialGoodsId).collect(Collectors.toList());
        List<MaterialGoodsDTO> unitRows = materialGoodsCandidateRepository.resolveUnitRows(shortlistIds);
        Map<UUID, List<MaterialGoodsDTO>> rowsByMaterialId = unitRows.stream().collect(Collectors.groupingBy(MaterialGoodsDTO::getId));

        InvoiceMatchingResult.Builder resultBuilder = InvoiceMatchingResult.newBuilder().setStatus("SUGGESTED").setConfidence(top1.getScore());
        resultBuilder.setMatched(toMatchedMaterialGoods(top1, rowsByMaterialId));
        for (int i = 1; i < candidates.size(); i++) {
            resultBuilder.addCandidates(toMatchedMaterialGoods(candidates.get(i), rowsByMaterialId));
        }
        List<OnlineEvaluationCandidate> evaluationCandidates = new ArrayList<>(candidates.size());
        for (int i = 0; i < candidates.size(); i++) {
            Candidate candidate = candidates.get(i);
            evaluationCandidates.add(new OnlineEvaluationCandidate(candidate.getMaterialGoodsId().toString(), i + 1,
                candidate.getSource() == Candidate.Source.EXACT, candidate.getScore(), null, null, null, null,
                candidate.getScore()));
        }
        return new SearchResult(resultBuilder.build(), top1.getSource() == Candidate.Source.EXACT, evaluationCandidates);
    }

    private SearchResult matchHybrid(List<HybridMaterialCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) { return SearchResult.unmatched(); }
        InvoiceMatchingResult.Builder result = InvoiceMatchingResult.newBuilder()
            .setStatus("SUGGESTED")
            .setConfidence(candidates.get(0).getScore())
            .setMatched(toMatchedMaterialGoods(candidates.get(0)));
        for (int i = 1; i < candidates.size(); i++) { result.addCandidates(toMatchedMaterialGoods(candidates.get(i))); }
        List<OnlineEvaluationCandidate> evaluationCandidates = new ArrayList<>(candidates.size());
        for (int i = 0; i < candidates.size(); i++) {
            HybridMaterialCandidate candidate = candidates.get(i);
            evaluationCandidates.add(new OnlineEvaluationCandidate(candidate.getDocument().getMaterialGoodsId(), i + 1,
                candidate.isExact(), candidate.getLexicalScore(), candidate.getSemanticScore(), candidate.getRrfScore(),
                candidate.getAttributePenalty(), candidate.getRerankerScore(), candidate.getScore()));
        }
        return new SearchResult(result.build(), candidates.get(0).isExact(), evaluationCandidates);
    }

    private MatchedMaterialGoods toMatchedMaterialGoods(HybridMaterialCandidate candidate) {
        MaterialSearchDocument document = candidate.getDocument();
        MatchedMaterialGoods.Builder builder = MatchedMaterialGoods.newBuilder().setScore(candidate.getScore());
        if (document.getUnits().isEmpty()) {
            builder.addRows(toRow(document, null));
        } else {
            for (MaterialSearchUnit unit : document.getUnits()) { builder.addRows(toRow(document, unit)); }
        }
        return builder.build();
    }

    private MaterialGoodsRow toRow(MaterialSearchDocument document, MaterialSearchUnit unit) {
        return MaterialGoodsRow.newBuilder()
            .setMaterialGoodsId(value(document.getMaterialGoodsId()))
            .setMaterialGoodsCode(value(document.getMaterialGoodsCode()))
            .setMaterialGoodsName(value(document.getMaterialGoodsName()))
            .setRepositoryId(value(document.getRepositoryId()))
            .setReponsitoryAccount(value(document.getReponsitoryAccount()))
            .setRevenueAccount(value(document.getRevenueAccount()))
            .setExpenseAccount(value(document.getExpenseAccount()))
            .setUnitId(unit == null ? "" : value(unit.getUnitId()))
            .setUnitName(unit == null ? "" : value(unit.getUnitName()))
            .setConvertRate(unit == null ? 0d : unit.getConvertRate())
            .setFormula(unit == null ? "" : value(unit.getFormula()))
            .setMainUnit(unit != null && unit.isMainUnit())
            .setOrderNumber(unit == null ? 0 : unit.getOrderNumber())
            .build();
    }

    private void logShadow(String description, InvoiceMatchingResult legacy, List<HybridMaterialCandidate> hybrid) {
        String legacyId = legacy.hasMatched() && legacy.getMatched().getRowsCount() > 0
            ? legacy.getMatched().getRows(0).getMaterialGoodsId() : "";
        String hybridId = hybrid.isEmpty() ? "" : hybrid.get(0).getDocument().getMaterialGoodsId();
        log.info("[hybrid-shadow] sameTop1={} inputHash={}", legacyId.equals(hybridId),
            Integer.toHexString(description.hashCode()));
    }

    private static String value(String value) { return value == null ? "" : value; }

    private MatchedMaterialGoods toMatchedMaterialGoods(Candidate candidate, Map<UUID, List<MaterialGoodsDTO>> rowsByMaterialId) {
        MatchedMaterialGoods.Builder builder = MatchedMaterialGoods.newBuilder().setScore(candidate.getScore());
        List<MaterialGoodsDTO> rows = rowsByMaterialId.getOrDefault(candidate.getMaterialGoodsId(), Collections.emptyList());
        for (MaterialGoodsDTO row : rows) {
            builder.addRows(toRow(row));
        }
        return builder.build();
    }

    private MaterialGoodsRow toRow(MaterialGoodsDTO dto) {
        return MaterialGoodsRow
            .newBuilder()
            .setMaterialGoodsId(dto.getId() != null ? dto.getId().toString() : "")
            .setMaterialGoodsCode(dto.getMaterialGoodsCode() != null ? dto.getMaterialGoodsCode() : "")
            .setMaterialGoodsName(dto.getMaterialGoodsName() != null ? dto.getMaterialGoodsName() : "")
            .setRepositoryId(dto.getRepositoryID() != null ? dto.getRepositoryID().toString() : "")
            .setReponsitoryAccount(dto.getReponsitoryAccount() != null ? dto.getReponsitoryAccount() : "")
            .setRevenueAccount(dto.getRevenueAccount() != null ? dto.getRevenueAccount() : "")
            .setExpenseAccount(dto.getExpenseAccount() != null ? dto.getExpenseAccount() : "")
            .setUnitId(dto.getUnitID() != null ? dto.getUnitID().toString() : "")
            .setUnitName(dto.getUnitName() != null ? dto.getUnitName() : "")
            .setConvertRate(dto.getConvertRate() != null ? dto.getConvertRate().doubleValue() : 0d)
            .setFormula(dto.getFormula() != null ? dto.getFormula() : "")
            .setMainUnit(dto.getMainUnit() != null && dto.getMainUnit())
            .setOrderNumber(dto.getOrderNumber() != null ? dto.getOrderNumber() : 0)
            .build();
    }

    @Override
    public void submitFeedback(MappingFeedbackRequest request, StreamObserver<MappingFeedbackResponse> responseObserver) {
        Instant start = Instant.now();
        log.info(
            "[gRPC<-mono] submitFeedback | evaluation={}",
            !request.getEvaluationExposureId().isEmpty()
        );
        boolean evaluationLogged = false;
        try {
            evaluationLogged = onlineEvaluationService.recordFeedback(request);
        } catch (RuntimeException error) {
            log.error("Online evaluation feedback logging failed; history persistence will still be attempted", error);
        }
        if (habitProperties.isFeedbackSourceBe()) {
            responseObserver.onNext(MappingFeedbackResponse.newBuilder().setSuccess(evaluationLogged).build());
            responseObserver.onCompleted();
            return;
        }
        try {
            String selectedId = request.getSelectedMaterialGoodsId();
            List<String> presentedCandidates = request.getPresentedCandidatesList();
            int rankIndex = presentedCandidates.indexOf(selectedId);

            MaterialGoodsMappingHistory history = new MaterialGoodsMappingHistory();
            history.setId(UUID.randomUUID());
            history.setCompanyId(UUID.fromString(request.getCompanyId()));
            history.setUserId(emptyToNull(request.getUserId()));
            history.setInvoiceId(emptyToNull(request.getInvoiceId()));
            history.setExternalItemId(emptyToNull(request.getExternalItemId()));
            history.setRawInput(emptyToNull(request.getRawInput()));
            history.setMaterialGoodsId(selectedId.isEmpty() ? null : UUID.fromString(selectedId));
            // rankIndex < 0 (khong thay trong presentedCandidates) -> selectedRank null: hoac user
            // tu tim/nhap tay ngoai danh sach goi y, hoac caller chua truyen presentedCandidates
            // (Luong 1/2 hien tai chua lam viec nay o BE/dbtservice - Phase 1 chi chuan bi san cho
            // khi co du lieu that). Giu Top-1 khong co nghia la he thong auto-map.
            history.setSelectedRank(rankIndex >= 0 ? rankIndex + 1 : null);
            history.setWasTop1(rankIndex == 0);
            history.setWasAutoMatched(false);
            history.setCreatedDate(LocalDateTime.now());
            mappingHistoryRepository.save(history);

            log.info("[gRPC OK] submitFeedback | {}ms | id={}", Duration.between(start, Instant.now()).toMillis(), history.getId());
            responseObserver.onNext(MappingFeedbackResponse.newBuilder().setSuccess(true).build());
            responseObserver.onCompleted();
        } catch (Exception e) {
            if (evaluationLogged) {
                onlineEvaluationService.recordHistoryFailure();
                log.error("Mapping history persistence failed after evaluation event was recorded", e);
                responseObserver.onNext(MappingFeedbackResponse.newBuilder().setSuccess(true).build());
                responseObserver.onCompleted();
                return;
            }
            log.error("[gRPC FAIL] submitFeedback | {}ms | error={}", Duration.between(start, Instant.now()).toMillis(), e.getMessage(), e);
            responseObserver.onError(e);
        }
    }

    private String emptyToNull(String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    private static class HybridAttempt {
        private final List<List<HybridMaterialCandidate>> candidates;
        private final String failureReason;
        private List<AdaptiveQueryResult> adaptive;

        private HybridAttempt(List<List<HybridMaterialCandidate>> candidates, String failureReason) {
            this.candidates = candidates;
            this.failureReason = failureReason;
        }

        private static HybridAttempt success(List<List<HybridMaterialCandidate>> candidates) {
            return new HybridAttempt(candidates, null);
        }

        private static HybridAttempt adaptiveSuccess(List<AdaptiveQueryResult> results) {
            List<List<HybridMaterialCandidate>> candidates = new ArrayList<>();
            for (AdaptiveQueryResult result : results) { candidates.add(result.getCandidates()); }
            HybridAttempt attempt = success(candidates);
            attempt.adaptive = results;
            return attempt;
        }

        private static HybridAttempt failure(String reason) { return new HybridAttempt(null, reason); }
    }

    private static class SearchResult {
        private final InvoiceMatchingResult result;
        private final boolean exactTop1;
        private final List<OnlineEvaluationCandidate> candidates;

        private SearchResult(InvoiceMatchingResult result, boolean exactTop1,
            List<OnlineEvaluationCandidate> candidates) {
            this.result = result;
            this.exactTop1 = exactTop1;
            this.candidates = candidates;
        }

        private static SearchResult unmatched() {
            return new SearchResult(UNMATCHED, false, Collections.emptyList());
        }

        private SearchResult withEvaluation(OnlineEvaluationExposure exposure) {
            InvoiceMatchingResult evaluated = result.toBuilder()
                .setEvaluationExposureId(exposure.getExposureId())
                .setEvaluationRequired(exposure.isEvaluationRequired())
                .build();
            return new SearchResult(evaluated, exactTop1, candidates);
        }
    }
}
