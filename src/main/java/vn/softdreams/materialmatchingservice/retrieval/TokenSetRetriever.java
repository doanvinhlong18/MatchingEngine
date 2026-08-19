package vn.softdreams.materialmatchingservice.retrieval;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import vn.softdreams.materialmatchingservice.domain.Candidate;
import vn.softdreams.materialmatchingservice.domain.MaterialGoodsCandidateRow;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;
import vn.softdreams.materialmatchingservice.query.QueryNormalizer;

/**
 * Muc 12.3: Jaccard J(A,B) = |A intersect B| / |A union B| tren token set - xu ly case cung token
 * nhung khac thu tu (muc 4 Case 4). Moi vat tu deu duoc cham diem, ke ca score 0, de union luon co
 * the xep hang Top-K va auto-fill Top-1 khi catalog khong rong.
 */
@Component
public class TokenSetRetriever implements CandidateRetriever {

    @Autowired
    private QueryNormalizer queryNormalizer;

    @Override
    public List<Candidate> retrieve(QueryFeatures query, List<MaterialGoodsCandidateRow> pool) {
        Set<String> queryTokens = new HashSet<>(query.getTokens());
        List<Candidate> results = new ArrayList<>();
        for (MaterialGoodsCandidateRow row : pool) {
            Set<String> candidateNameTokens = new HashSet<>(queryNormalizer.tokenize(queryNormalizer.toUnaccentedLower(row.getMaterialGoodsName())));
            Set<String> candidateCodeTokens = new HashSet<>(queryNormalizer.tokenize(queryNormalizer.toUnaccentedLower(row.getMaterialGoodsCode())));
            double score = Math.max(jaccard(queryTokens, candidateNameTokens), jaccard(queryTokens, candidateCodeTokens));
            results.add(new Candidate(row.getId(), row.getMaterialGoodsCode(), row.getMaterialGoodsName(), score, Candidate.Source.TOKEN_SET));
        }
        return results;
    }

    private double jaccard(Set<String> a, Set<String> b) {
        if (a.isEmpty() && b.isEmpty()) {
            return 0;
        }
        Set<String> intersection = new HashSet<>(a);
        intersection.retainAll(b);
        Set<String> union = new HashSet<>(a);
        union.addAll(b);
        return union.isEmpty() ? 0 : (double) intersection.size() / union.size();
    }
}
