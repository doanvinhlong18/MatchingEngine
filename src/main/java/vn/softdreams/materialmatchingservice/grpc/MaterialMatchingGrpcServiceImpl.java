package vn.softdreams.materialmatchingservice.grpc;

import core.eb.model.dto.MaterialGoodsDTO;
import io.grpc.stub.StreamObserver;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import net.devh.boot.grpc.server.service.GrpcService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
import vn.softdreams.materialmatchingservice.query.QueryFeatures;
import vn.softdreams.materialmatchingservice.query.QueryProcessor;
import vn.softdreams.materialmatchingservice.repository.MaterialGoodsCandidateRepository;
import vn.softdreams.materialmatchingservice.repository.MaterialGoodsMappingHistoryRepository;
import vn.softdreams.materialmatchingservice.retrieval.CandidateUnionService;
import vn.softdreams.materialmatchingservice.config.multirouting.MaterialMatchingDataSourceContextHolder;
import vn.softdreams.materialmatchingservice.search.HybridMaterialCandidate;
import vn.softdreams.materialmatchingservice.search.HybridMaterialSearchService;
import vn.softdreams.materialmatchingservice.search.MaterialSearchDocument;
import vn.softdreams.materialmatchingservice.search.MaterialSearchProperties;
import vn.softdreams.materialmatchingservice.search.MaterialSearchUnit;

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

    @Override
    public void match(MatchRequest request, StreamObserver<MatchResponse> responseObserver) {
        Instant start = Instant.now();
        log.info("[gRPC<-mono] match | companyId={} count={}", request.getCompanyId(), request.getDescriptionsCount());
        try {
            UUID companyId = request.getCompanyId().isEmpty() ? null : UUID.fromString(request.getCompanyId());
            List<QueryFeatures> features = new ArrayList<>(request.getDescriptionsCount());
            for (String description : request.getDescriptionsList()) {
                features.add(description == null || description.isEmpty() ? null : queryProcessor.process(description, companyId));
            }
            List<List<HybridMaterialCandidate>> hybrid = tryHybrid(companyId, features);
            boolean useHybrid = searchProperties.getMode() == MaterialSearchProperties.Mode.HYBRID && hybrid != null;
            List<MaterialGoodsCandidateRow> pool = useHybrid ? Collections.emptyList() :
                (companyId != null ? materialGoodsCandidateRepository.findCandidatePool(companyId) : Collections.emptyList());
            MatchResponse.Builder builder = MatchResponse.newBuilder();
            for (int i = 0; i < request.getDescriptionsCount(); i++) {
                String description = request.getDescriptions(i);
                InvoiceMatchingResult result = useHybrid
                    ? matchHybrid(hybrid.get(i))
                    : matchLegacy(features.get(i), pool);
                builder.putResults(description, result);
                if (searchProperties.getMode() == MaterialSearchProperties.Mode.SHADOW && hybrid != null && features.get(i) != null) {
                    logShadow(description, result, hybrid.get(i));
                }
            }

            log.info("[gRPC OK] match | {}ms | resultCount={}", Duration.between(start, Instant.now()).toMillis(), request.getDescriptionsCount());
            responseObserver.onNext(builder.build());
            responseObserver.onCompleted();
        } catch (Exception e) {
            log.error("[gRPC FAIL] match | {}ms | error={}", Duration.between(start, Instant.now()).toMillis(), e.getMessage(), e);
            responseObserver.onError(e);
        }
    }

    private List<List<HybridMaterialCandidate>> tryHybrid(UUID companyId, List<QueryFeatures> features) {
        if (searchProperties.getMode() == MaterialSearchProperties.Mode.LEGACY || hybridSearchService == null || companyId == null) {
            return null;
        }
        List<QueryFeatures> searchable = new ArrayList<>(features.size());
        for (QueryFeatures feature : features) {
            searchable.add(feature == null ? new QueryFeatures("", "", "", "", Collections.emptyList(), Collections.emptyMap()) : feature);
        }
        try {
            List<List<HybridMaterialCandidate>> result = hybridSearchService.search(companyId,
                MaterialMatchingDataSourceContextHolder.get(), searchable);
            for (int i = 0; i < features.size(); i++) {
                if (features.get(i) != null && result.get(i).isEmpty()) {
                    log.warn("Hybrid tenant coverage is empty; falling back the full request to legacy");
                    return null;
                }
            }
            return result;
        } catch (RuntimeException error) {
            log.warn("Hybrid search unavailable; falling back the full request to legacy: {}", error.getMessage());
            return null;
        }
    }

    private InvoiceMatchingResult matchLegacy(QueryFeatures features, List<MaterialGoodsCandidateRow> pool) {
        if (features == null || pool.isEmpty()) {
            return UNMATCHED;
        }
        List<Candidate> candidates = candidateUnionService.union(features, pool);
        if (candidates.isEmpty()) {
            return UNMATCHED;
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
        return resultBuilder.build();
    }

    private InvoiceMatchingResult matchHybrid(List<HybridMaterialCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) { return UNMATCHED; }
        InvoiceMatchingResult.Builder result = InvoiceMatchingResult.newBuilder()
            .setStatus("SUGGESTED")
            .setConfidence(candidates.get(0).getScore())
            .setMatched(toMatchedMaterialGoods(candidates.get(0)));
        for (int i = 1; i < candidates.size(); i++) { result.addCandidates(toMatchedMaterialGoods(candidates.get(i))); }
        return result.build();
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
        log.info("[hybrid-shadow] sameTop1={} inputHash={} legacy={} hybrid={}", legacyId.equals(hybridId),
            Integer.toHexString(description.hashCode()), legacyId, hybridId);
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
            "[gRPC<-mono] submitFeedback | companyId={} invoiceId={} externalItemId={}",
            request.getCompanyId(),
            request.getInvoiceId(),
            request.getExternalItemId()
        );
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
            // khi co du lieu that). wasAutoMatched = wasTop1 vi Phase 1 chua co tang AUTO_MATCHED
            // rieng (muc 3.3: ca AUTO_MATCHED lan SUGGESTED deu pre-fill Top-1 nhu nhau).
            history.setSelectedRank(rankIndex >= 0 ? rankIndex + 1 : null);
            history.setWasTop1(rankIndex == 0);
            history.setWasAutoMatched(rankIndex == 0);
            history.setCreatedDate(LocalDateTime.now());
            mappingHistoryRepository.save(history);

            log.info("[gRPC OK] submitFeedback | {}ms | id={}", Duration.between(start, Instant.now()).toMillis(), history.getId());
            responseObserver.onNext(MappingFeedbackResponse.newBuilder().setSuccess(true).build());
            responseObserver.onCompleted();
        } catch (Exception e) {
            log.error("[gRPC FAIL] submitFeedback | {}ms | error={}", Duration.between(start, Instant.now()).toMillis(), e.getMessage(), e);
            responseObserver.onError(e);
        }
    }

    private String emptyToNull(String value) {
        return value == null || value.isEmpty() ? null : value;
    }
}
