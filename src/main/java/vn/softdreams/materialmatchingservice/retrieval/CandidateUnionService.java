package vn.softdreams.materialmatchingservice.retrieval;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import vn.softdreams.materialmatchingservice.domain.Candidate;
import vn.softdreams.materialmatchingservice.domain.MaterialGoodsCandidateRow;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;

/**
 * Muc 13's Candidate Union - Phase 1 chi union 3 retriever thuan Java (Exact/TokenSet/Fuzzy),
 * chua co Memory/Semantic retriever (cac phase sau). Tat ca vat tu trong pool deu duoc cham diem;
 * merge theo materialGoodsId, giu score cao nhat khi 1 material duoc nhieu retriever cham. Ket
 * qua luon co Top-K khi catalog khong rong, phuc vu auto-fill Top-1 va cho phep user chon lai.
 */
@Component
public class CandidateUnionService {

    private static final int DEFAULT_TOP_K = 5;

    @Autowired
    private ExactRetriever exactRetriever;

    @Autowired
    private TokenSetRetriever tokenSetRetriever;

    @Autowired
    private FuzzyRetriever fuzzyRetriever;

    public List<Candidate> union(QueryFeatures query, List<MaterialGoodsCandidateRow> pool) {
        return union(query, pool, DEFAULT_TOP_K);
    }

    public List<Candidate> union(QueryFeatures query, List<MaterialGoodsCandidateRow> pool, int topK) {
        Map<UUID, Candidate> best = new LinkedHashMap<>();
        mergeIn(best, exactRetriever.retrieve(query, pool));
        mergeIn(best, tokenSetRetriever.retrieve(query, pool));
        mergeIn(best, fuzzyRetriever.retrieve(query, pool));

        return best
            .values()
            .stream()
            .sorted(
                Comparator
                    .comparingDouble(Candidate::getScore)
                    .reversed()
                    .thenComparing(Candidate::getMaterialGoodsCode, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
                    .thenComparing(candidate -> candidate.getMaterialGoodsId().toString())
            )
            .limit(topK)
            .collect(Collectors.toList());
    }

    private void mergeIn(Map<UUID, Candidate> best, List<Candidate> found) {
        for (Candidate candidate : found) {
            Candidate existing = best.get(candidate.getMaterialGoodsId());
            if (existing == null || candidate.getScore() > existing.getScore()) {
                best.put(candidate.getMaterialGoodsId(), candidate);
            }
        }
    }
}
