package vn.softdreams.materialmatchingservice.search;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import vn.softdreams.materialmatchingservice.domain.Candidate;
import vn.softdreams.materialmatchingservice.domain.MaterialGoodsCandidateRow;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;
import vn.softdreams.materialmatchingservice.query.QueryNormalizer;
import vn.softdreams.materialmatchingservice.retrieval.CandidateUnionService;

@Service
@ConditionalOnProperty(prefix = "material-matching.search", name = "enabled", havingValue = "true")
public class HybridMaterialSearchService {
    private static final Logger latencyLog = LoggerFactory.getLogger("MATERIAL_MATCH_LATENCY");
    private static final QueryNormalizer NORMALIZER = new QueryNormalizer();
    private final MaterialSearchProperties properties;
    private final CdcSourceRegistry sourceRegistry;
    private final ElasticsearchMaterialStore store;
    private final ObjectProvider<EmbeddingProvider> embeddingProvider;
    private final ObjectProvider<RerankerClient> rerankerClient;
    private final CandidateUnionService candidateUnion;
    private final MaterialAttributeValidator attributeValidator;
    private final MeterRegistry meterRegistry;

    public HybridMaterialSearchService(MaterialSearchProperties properties, CdcSourceRegistry sourceRegistry,
        ElasticsearchMaterialStore store, ObjectProvider<EmbeddingProvider> embeddingProvider,
        ObjectProvider<RerankerClient> rerankerClient, CandidateUnionService candidateUnion,
        MaterialAttributeValidator attributeValidator, MeterRegistry meterRegistry) {
        this.properties = properties;
        this.sourceRegistry = sourceRegistry;
        this.store = store;
        this.embeddingProvider = embeddingProvider;
        this.rerankerClient = rerankerClient;
        this.candidateUnion = candidateUnion;
        this.attributeValidator = attributeValidator;
        this.meterRegistry = meterRegistry;
    }

    public List<List<HybridMaterialCandidate>> search(UUID companyId, String routingKey, List<QueryFeatures> features) {
        if (companyId == null || features.isEmpty() || !store.isReadAliasReady()) {
            throw new SearchUnavailableException("Hybrid index is not READY");
        }
        CdcSourceRegistry.Source source = sourceRegistry.findByRoutingKey(routingKey)
            .orElseThrow(() -> new SearchUnavailableException("No CDC source for routing key " + routingKey));
        long started = System.nanoTime();
        long embeddingMs = -1, elasticsearchMs = -1, rankingMs = -1, rerankerMs = -1;
        int rerankRequests = 0, vectorCount = 0;
        String outcome = "error";
        try {
        long stageStarted = System.nanoTime();
        List<float[]> vectors = queryVectors(features);
        embeddingMs = elapsedMs(stageStarted);
        vectorCount = vectors == null ? 0 : vectors.size();
        List<MaterialSearchQuery> queries = new ArrayList<>(features.size());
        for (int i = 0; i < features.size(); i++) {
            QueryFeatures query = features.get(i);
            queries.add(toSearchQuery(query, vectors == null ? null : vectors.get(i)));
        }
        stageStarted = System.nanoTime();
        List<HybridSearchBranches> branches = store.search(source.getSourceId(), companyId.toString(), queries);
        elasticsearchMs = elapsedMs(stageStarted);
        List<List<HybridMaterialCandidate>> shortlists = new ArrayList<>(features.size());
        int shortlistSize = properties.getReranker().isEnabled()
            ? Math.max(5, properties.getReranker().getShortlistSize()) : 5;
        for (int i = 0; i < features.size(); i++) {
            List<HybridMaterialCandidate> ranked = rank(features.get(i), branches.get(i));
            List<HybridMaterialCandidate> validated = validateAttributes(features.get(i), ranked);
            shortlists.add(new ArrayList<>(validated.subList(0, Math.min(shortlistSize, validated.size()))));
        }
        rankingMs = elapsedMs(stageStarted);
        stageStarted = System.nanoTime();
        rerankRequests = rerank(features, shortlists);
        rerankerMs = elapsedMs(stageStarted);
        List<List<HybridMaterialCandidate>> results = new ArrayList<>(shortlists.size());
        for (List<HybridMaterialCandidate> shortlist : shortlists) {
            results.add(new ArrayList<>(shortlist.subList(0, Math.min(5, shortlist.size()))));
        }
        outcome = "ok";
        return results;
        } finally {
            latencyLog.info("stage=hybrid outcome={} count={} vectorCount={} embeddingBatches={} embeddingMs={} elasticsearchMs={} rankingMs={} rerankRequests={} rerankerMs={} totalMs={}",
                outcome, features.size(), vectorCount, vectorCount == 0 ? 0 : (vectorCount + Math.max(1, properties.getEmbedding().getBatchSize()) - 1) / Math.max(1, properties.getEmbedding().getBatchSize()),
                embeddingMs, elasticsearchMs, rankingMs, rerankRequests, rerankerMs, elapsedMs(started));
        }
    }

    private static long elapsedMs(long started) {
        return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }

    public boolean isReady() {
        return store.isReadAliasReady();
    }

    /** ADAPTIVE uses the same E5/BM25/kNN/RRF baseline, without invoking the GTE client. */
    public List<HybridBaselineResult> searchBaseline(UUID companyId, String routingKey, List<QueryFeatures> features) {
        if (companyId == null || features.isEmpty() || !store.isReadAliasReady()) {
            throw new SearchUnavailableException("Hybrid index is not READY");
        }
        CdcSourceRegistry.Source source = sourceRegistry.findByRoutingKey(routingKey)
            .orElseThrow(() -> new SearchUnavailableException("No CDC source for routing key"));
        long started = System.nanoTime();
        List<float[]> vectors = queryVectors(features);
        long embedded = System.nanoTime();
        List<MaterialSearchQuery> queries = new ArrayList<>();
        for (int i = 0; i < features.size(); i++) {
            queries.add(toSearchQuery(features.get(i), vectors == null ? null : vectors.get(i)));
        }
        List<HybridSearchBranches> branches = store.search(source.getSourceId(), companyId.toString(), queries);
        long retrieved = System.nanoTime();
        if (branches.size() != features.size()) { throw new SearchUnavailableException("Invalid retrieval batch size"); }
        List<HybridBaselineResult> results = new ArrayList<>();
        for (int i = 0; i < features.size(); i++) {
            results.add(new HybridBaselineResult(source.getSourceId(), rank(features.get(i), branches.get(i)), branches.get(i)));
        }
        latencyLog.info("stage=adaptive_baseline count={} embeddingMs={} elasticsearchMs={} totalMs={}",
            features.size(), java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(embedded - started),
            java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(retrieved - embedded), elapsedMs(started));
        return results;
    }

    /** Dung chung cho runtime va harness benchmark/trace de truy van ES giong het nhau. */
    public static MaterialSearchQuery toSearchQuery(QueryFeatures query, float[] vector) {
        String accented = query.getSemanticText();
        return new MaterialSearchQuery(query.getLexicalKey(), query.getRetrievalText(), accented,
            NORMALIZER.headPhrase(accented), List.copyOf(query.getAttributes().getModelCodes()), vector);
    }

    private List<float[]> queryVectors(List<QueryFeatures> features) {
        EmbeddingProvider provider = embeddingProvider.getIfAvailable();
        if (provider == null) {
            meterRegistry.counter("material_matching.search.fallback", "reason", "embedding_disabled").increment();
            return null;
        }
        List<String> texts = new ArrayList<>(features.size());
        for (QueryFeatures feature : features) { texts.add(feature.getSemanticText()); }
        try { return provider.embedQueries(texts); }
        catch (RuntimeException error) {
            meterRegistry.counter("material_matching.search.fallback", "reason", "embedding_error").increment();
            return null;
        }
    }

    private List<HybridMaterialCandidate> rank(QueryFeatures query, HybridSearchBranches branches) {
        if (query.getOriginalText() == null || query.getOriginalText().trim().isEmpty()) { return Collections.emptyList(); }
        Map<String, Accumulator> union = new LinkedHashMap<>();
        addRanks(union, branches.getLexical(), true);
        addRanks(union, branches.getSemantic(), false);
        if (union.isEmpty()) { return Collections.emptyList(); }
        List<MaterialGoodsCandidateRow> pool = new ArrayList<>(union.size());
        for (Accumulator value : union.values()) {
            MaterialSearchDocument document = value.document;
            pool.add(new MaterialGoodsCandidateRow(UUID.fromString(document.getMaterialGoodsId()),
                document.getMaterialGoodsCode(), document.getMaterialGoodsName()));
        }
        Map<UUID, Double> legacyScores = new HashMap<>();
        for (Candidate candidate : candidateUnion.union(query, pool, pool.size())) {
            legacyScores.put(candidate.getMaterialGoodsId(), candidate.getScore());
        }
        double maximumRrf = 2d / (properties.getRrfK() + 1d);
        List<HybridMaterialCandidate> ranked = new ArrayList<>(union.size());
        for (Accumulator value : union.values()) {
            MaterialSearchDocument document = value.document;
            // Khoa exact tinh lai tu ten/ma goc: normalizedName trong index co the duoc tao boi
            // normalizer cu (mat "đ"), khong nen la nguon duy nhat cho exact.
            boolean exact = equals(query.getLexicalKey(), document.getNormalizedCode()) ||
                equals(query.getLexicalKey(), document.getNormalizedName()) ||
                equals(query.getLexicalKey(), NORMALIZER.toLexicalKey(document.getMaterialGoodsCode())) ||
                equals(query.getLexicalKey(), NORMALIZER.toLexicalKey(document.getMaterialGoodsName()));
            double rrf = value.rrf / maximumRrf;
            double tie = legacyScores.getOrDefault(UUID.fromString(document.getMaterialGoodsId()), 0d);
            ranked.add(new HybridMaterialCandidate(document, exact ? 1d : Math.min(0.999d, rrf), exact, tie,
                exact ? 1d : Math.min(0.999d, rrf), 0d, value.lexicalScore, value.semanticScore));
        }
        ranked.sort(Comparator.comparing(HybridMaterialCandidate::isExact).reversed()
            .thenComparing(Comparator.comparingDouble(HybridMaterialCandidate::getScore).reversed())
            .thenComparing(Comparator.comparingDouble(HybridMaterialCandidate::getLexicalTieBreak).reversed())
            .thenComparing(value -> safe(value.getDocument().getMaterialGoodsCode()), String.CASE_INSENSITIVE_ORDER)
            .thenComparing(value -> value.getDocument().getMaterialGoodsId()));
        return ranked;
    }

    private List<HybridMaterialCandidate> validateAttributes(QueryFeatures query, List<HybridMaterialCandidate> base) {
        if (!properties.getAttributes().isEnabled() || base.isEmpty()) { return base; }
        List<HybridMaterialCandidate> accepted = new ArrayList<>(base.size());
        for (HybridMaterialCandidate candidate : base) {
            if (candidate.isExact()) {
                meterRegistry.counter("material_matching.attribute.candidate", "outcome", "exact_bypass").increment();
                accepted.add(candidate); continue;
            }
            AttributeValidationResult validation = attributeValidator.validate(query, candidate.getDocument());
            for (String conflict : validation.getHardConflicts()) {
                meterRegistry.counter("material_matching.attribute.conflict", "kind", conflict, "severity", "hard").increment();
            }
            for (String conflict : validation.getSoftConflicts()) {
                meterRegistry.counter("material_matching.attribute.conflict", "kind", conflict, "severity", "soft").increment();
            }
            double hardPenalty = properties.getAttributes().getHardPenalty();
            if (!validation.isHardRejected()) {
                meterRegistry.counter("material_matching.attribute.candidate", "outcome", "accepted").increment();
                accepted.add(candidate.withAttributeScore(
                    clamp(candidate.getScore() - validation.getPenalty()), validation.getPenalty()));
            } else if (hardPenalty >= 0d) {
                // Day xuong thay vi loai: truoc day ung vien dung loai hang nhung lech quy cach (vd
                // "Nuoc khoang ... 355ml" cho query 500ml) bi loai khoi danh sach, chi con lai ung vien
                // khac loai hang. Validate tren toan union (khong chi top-5) de con du ung vien sach.
                meterRegistry.counter("material_matching.attribute.candidate", "outcome", "hard_penalized").increment();
                double penalty = validation.getPenalty() + hardPenalty;
                accepted.add(candidate.withAttributeScore(clamp(candidate.getScore() - penalty), penalty));
            } else {
                meterRegistry.counter("material_matching.attribute.candidate", "outcome", "hard_rejected").increment();
            }
        }
        if (accepted.isEmpty()) {
            meterRegistry.counter("material_matching.attribute.fallback", "reason", "all_rejected").increment();
            return base;
        }
        sortFinal(accepted, false);
        return accepted;
    }

    private int rerank(List<QueryFeatures> queries, List<List<HybridMaterialCandidate>> shortlists) {
        if (!properties.getReranker().isEnabled()) { return 0; }
        RerankerClient client = rerankerClient.getIfAvailable();
        if (client == null) {
            meterRegistry.counter("material_matching.reranker.fallback", "reason", "client_unavailable").increment(shortlists.size());
            return 0;
        }
        List<RerankRequest> requests = new ArrayList<>();
        List<Integer> requestIndexes = new ArrayList<>();
        for (int i = 0; i < shortlists.size(); i++) {
            List<HybridMaterialCandidate> shortlist = shortlists.get(i);
            meterRegistry.summary("material_matching.reranker.shortlist_size").record(shortlist.size());
            if (shortlist.size() < 2) {
                meterRegistry.counter("material_matching.reranker.skipped", "reason", "shortlist_too_small").increment();
                continue;
            }
            if (shortlist.get(0).isExact()) {
                meterRegistry.counter("material_matching.reranker.skipped", "reason", "exact_top1").increment();
                continue;
            }
            if (!isAmbiguous(shortlist)) {
                meterRegistry.counter("material_matching.reranker.skipped", "reason", "not_ambiguous").increment();
                continue;
            }
            List<String> texts = new ArrayList<>(shortlist.size());
            for (HybridMaterialCandidate candidate : shortlist) { texts.add(rerankerText(candidate.getDocument())); }
            requests.add(new RerankRequest(queries.get(i).getOriginalText(), texts));
            requestIndexes.add(i);
        }
        if (requests.isEmpty()) { return 0; }
        List<RerankOutcome> outcomes;
        try { outcomes = client.rerank(requests); }
        catch (RuntimeException error) {
            meterRegistry.counter("material_matching.reranker.fallback", "reason", "batch_error").increment(requests.size());
            return requests.size();
        }
        if (outcomes.size() != requests.size()) {
            meterRegistry.counter("material_matching.reranker.fallback", "reason", "invalid_batch_size").increment(requests.size());
            return requests.size();
        }
        for (int i = 0; i < outcomes.size(); i++) {
            RerankOutcome outcome = outcomes.get(i);
            if (!outcome.isSuccess()) {
                meterRegistry.counter("material_matching.reranker.fallback", "reason", safeReason(outcome.getFailureReason())).increment();
                continue;
            }
            int queryIndex = requestIndexes.get(i);
            List<HybridMaterialCandidate> shortlist = shortlists.get(queryIndex);
            if (outcome.getScores().size() != shortlist.size()) {
                meterRegistry.counter("material_matching.reranker.fallback", "reason", "invalid_score_count").increment();
                continue;
            }
            List<HybridMaterialCandidate> reranked = new ArrayList<>(shortlist.size());
            boolean valid = true;
            for (int j = 0; j < shortlist.size(); j++) {
                double score = outcome.getScores().get(j);
                if (!Double.isFinite(score)) { valid = false; break; }
                HybridMaterialCandidate candidate = shortlist.get(j);
                reranked.add(candidate.isExact() ? candidate :
                    candidate.withRerankerScore(clamp(score - candidate.getAttributePenalty()), score));
            }
            if (!valid) {
                meterRegistry.counter("material_matching.reranker.fallback", "reason", "non_finite_score").increment();
                continue;
            }
            sortFinal(reranked, true);
            shortlists.set(queryIndex, reranked);
        }
        return requests.size();
    }

    private boolean isAmbiguous(List<HybridMaterialCandidate> shortlist) {
        double margin = Math.max(0d, properties.getReranker().getAmbiguityMargin());
        return shortlist.get(0).getScore() - shortlist.get(1).getScore() <= margin;
    }

    private static void sortFinal(List<HybridMaterialCandidate> ranked, boolean reranked) {
        Comparator<HybridMaterialCandidate> comparator = Comparator.comparing(HybridMaterialCandidate::isExact).reversed()
            .thenComparing(Comparator.comparingDouble(HybridMaterialCandidate::getScore).reversed())
            .thenComparing(Comparator.comparingDouble(HybridMaterialCandidate::getRrfScore).reversed());
        if (!reranked) {
            comparator = comparator.thenComparing(Comparator.comparingDouble(HybridMaterialCandidate::getLexicalTieBreak).reversed());
        }
        ranked.sort(comparator
            .thenComparing(value -> safe(value.getDocument().getMaterialGoodsCode()), String.CASE_INSENSITIVE_ORDER)
            .thenComparing(value -> value.getDocument().getMaterialGoodsId()));
    }

    private static String rerankerText(MaterialSearchDocument document) {
        StringBuilder text = new StringBuilder(safe(document.getMaterialGoodsName()))
            .append(" | ").append(safe(document.getMaterialGoodsCode()));
        for (MaterialSearchUnit unit : document.getUnits()) {
            if (unit.getUnitName() != null && !unit.getUnitName().trim().isEmpty()) { text.append(" | ").append(unit.getUnitName()); }
        }
        return text.toString();
    }

    private static double clamp(double value) { return Math.max(0d, Math.min(0.999d, value)); }
    private static String safeReason(String value) { return value == null || !value.matches("[a-zA-Z0-9_-]+") ? "unknown" : value; }

    private void addRanks(Map<String, Accumulator> union, List<MaterialSearchHit> hits, boolean lexical) {
        for (MaterialSearchHit hit : hits) {
            String id = hit.getDocument().getMaterialGoodsId();
            Accumulator accumulator = union.computeIfAbsent(id, ignored -> new Accumulator(hit.getDocument()));
            accumulator.rrf += 1d / (properties.getRrfK() + hit.getRank());
            if (lexical) {
                accumulator.lexicalScore = maximum(accumulator.lexicalScore, hit.getScore());
            } else {
                accumulator.semanticScore = maximum(accumulator.semanticScore, hit.getScore());
            }
        }
    }

    private static Double maximum(Double current, double candidate) {
        return current == null ? candidate : Math.max(current, candidate);
    }

    private static boolean equals(String left, String right) { return left != null && right != null && left.equalsIgnoreCase(right); }
    private static String safe(String value) { return value == null ? "" : value; }

    private static class Accumulator {
        private final MaterialSearchDocument document;
        private double rrf;
        private Double lexicalScore;
        private Double semanticScore;
        Accumulator(MaterialSearchDocument document) { this.document = document; }
    }

    public static class SearchUnavailableException extends RuntimeException {
        public SearchUnavailableException(String message) { super(message); }
    }
}
