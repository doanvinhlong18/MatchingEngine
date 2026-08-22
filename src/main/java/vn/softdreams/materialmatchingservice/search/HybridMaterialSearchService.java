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
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import vn.softdreams.materialmatchingservice.domain.Candidate;
import vn.softdreams.materialmatchingservice.domain.MaterialGoodsCandidateRow;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;
import vn.softdreams.materialmatchingservice.retrieval.CandidateUnionService;

@Service
@ConditionalOnProperty(prefix = "material-matching.search", name = "enabled", havingValue = "true")
public class HybridMaterialSearchService {
    private final MaterialSearchProperties properties;
    private final CdcSourceRegistry sourceRegistry;
    private final ElasticsearchMaterialStore store;
    private final ObjectProvider<EmbeddingProvider> embeddingProvider;
    private final CandidateUnionService candidateUnion;
    private final MeterRegistry meterRegistry;

    public HybridMaterialSearchService(MaterialSearchProperties properties, CdcSourceRegistry sourceRegistry,
        ElasticsearchMaterialStore store, ObjectProvider<EmbeddingProvider> embeddingProvider,
        CandidateUnionService candidateUnion, MeterRegistry meterRegistry) {
        this.properties = properties;
        this.sourceRegistry = sourceRegistry;
        this.store = store;
        this.embeddingProvider = embeddingProvider;
        this.candidateUnion = candidateUnion;
        this.meterRegistry = meterRegistry;
    }

    public List<List<HybridMaterialCandidate>> search(UUID companyId, String routingKey, List<QueryFeatures> features) {
        if (companyId == null || features.isEmpty() || !store.isReadAliasReady()) {
            throw new SearchUnavailableException("Hybrid index is not READY");
        }
        CdcSourceRegistry.Source source = sourceRegistry.findByRoutingKey(routingKey)
            .orElseThrow(() -> new SearchUnavailableException("No CDC source for routing key " + routingKey));
        List<float[]> vectors = queryVectors(features);
        List<MaterialSearchQuery> queries = new ArrayList<>(features.size());
        for (int i = 0; i < features.size(); i++) {
            QueryFeatures query = features.get(i);
            queries.add(new MaterialSearchQuery(query.getLexicalKey(), query.getRetrievalText(), vectors == null ? null : vectors.get(i)));
        }
        List<HybridSearchBranches> branches = store.search(source.getSourceId(), companyId.toString(), queries);
        List<List<HybridMaterialCandidate>> results = new ArrayList<>(features.size());
        for (int i = 0; i < features.size(); i++) { results.add(rank(features.get(i), branches.get(i))); }
        return results;
    }

    private List<float[]> queryVectors(List<QueryFeatures> features) {
        EmbeddingProvider provider = embeddingProvider.getIfAvailable();
        if (provider == null) {
            meterRegistry.counter("material_matching.search.fallback", "reason", "embedding_disabled").increment();
            return null;
        }
        List<String> texts = new ArrayList<>(features.size());
        for (QueryFeatures feature : features) { texts.add(feature.getRetrievalText()); }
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
            boolean exact = equals(query.getLexicalKey(), document.getNormalizedCode()) ||
                equals(query.getLexicalKey(), document.getNormalizedName());
            double rrf = value.rrf / maximumRrf;
            double tie = legacyScores.getOrDefault(UUID.fromString(document.getMaterialGoodsId()), 0d);
            ranked.add(new HybridMaterialCandidate(document, exact ? 1d : Math.min(0.999d, rrf), exact, tie));
        }
        ranked.sort(Comparator.comparing(HybridMaterialCandidate::isExact).reversed()
            .thenComparing(Comparator.comparingDouble(HybridMaterialCandidate::getScore).reversed())
            .thenComparing(Comparator.comparingDouble(HybridMaterialCandidate::getLexicalTieBreak).reversed())
            .thenComparing(value -> safe(value.getDocument().getMaterialGoodsCode()), String.CASE_INSENSITIVE_ORDER)
            .thenComparing(value -> value.getDocument().getMaterialGoodsId()));
        return ranked.subList(0, Math.min(5, ranked.size()));
    }

    private void addRanks(Map<String, Accumulator> union, List<MaterialSearchHit> hits, boolean lexical) {
        for (MaterialSearchHit hit : hits) {
            String id = hit.getDocument().getMaterialGoodsId();
            Accumulator accumulator = union.computeIfAbsent(id, ignored -> new Accumulator(hit.getDocument()));
            accumulator.rrf += 1d / (properties.getRrfK() + hit.getRank());
            if (lexical) { accumulator.lexicalScore = Math.max(accumulator.lexicalScore, hit.getScore()); }
        }
    }

    private static boolean equals(String left, String right) { return left != null && right != null && left.equalsIgnoreCase(right); }
    private static String safe(String value) { return value == null ? "" : value; }

    private static class Accumulator {
        private final MaterialSearchDocument document;
        private double rrf;
        private double lexicalScore;
        Accumulator(MaterialSearchDocument document) { this.document = document; }
    }

    public static class SearchUnavailableException extends RuntimeException {
        public SearchUnavailableException(String message) { super(message); }
    }
}
