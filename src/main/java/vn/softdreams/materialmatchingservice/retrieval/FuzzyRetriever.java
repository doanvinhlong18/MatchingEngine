package vn.softdreams.materialmatchingservice.retrieval;

import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import vn.softdreams.materialmatchingservice.domain.Candidate;
import vn.softdreams.materialmatchingservice.domain.MaterialGoodsCandidateRow;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;
import vn.softdreams.materialmatchingservice.query.QueryNormalizer;

/**
 * Muc 12.4: normalized Levenshtein distance score - xu ly typo (muc 4 Case 7, VD "ha tin" vs "ha
 * tien"). Moi vat tu deu duoc cham diem thay vi cat theo threshold, de union co the xep hang toan
 * bo catalog va luon tra Top-K.
 */
@Component
public class FuzzyRetriever implements CandidateRetriever {

    @Autowired
    private QueryNormalizer queryNormalizer;

    @Override
    public List<Candidate> retrieve(QueryFeatures query, List<MaterialGoodsCandidateRow> pool) {
        List<Candidate> results = new ArrayList<>();
        String queryKey = query.getLexicalKey();
        for (MaterialGoodsCandidateRow row : pool) {
            String candidateNameKey = queryNormalizer.toLexicalKey(row.getMaterialGoodsName());
            String candidateCodeKey = queryNormalizer.toLexicalKey(row.getMaterialGoodsCode());
            double score = Math.max(normalizedSimilarity(queryKey, candidateNameKey), normalizedSimilarity(queryKey, candidateCodeKey));
            results.add(new Candidate(row.getId(), row.getMaterialGoodsCode(), row.getMaterialGoodsName(), score, Candidate.Source.FUZZY));
        }
        return results;
    }

    private double normalizedSimilarity(String a, String b) {
        int maxLen = Math.max(a.length(), b.length());
        if (maxLen == 0) {
            return 1.0;
        }
        int distance = levenshteinDistance(a, b);
        return 1.0 - ((double) distance / maxLen);
    }

    private int levenshteinDistance(String a, String b) {
        int[][] dp = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) {
            dp[i][0] = i;
        }
        for (int j = 0; j <= b.length(); j++) {
            dp[0][j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                dp[i][j] = Math.min(Math.min(dp[i - 1][j] + 1, dp[i][j - 1] + 1), dp[i - 1][j - 1] + cost);
            }
        }
        return dp[a.length()][b.length()];
    }
}
