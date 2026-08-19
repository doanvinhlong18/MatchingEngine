package vn.softdreams.materialmatchingservice.retrieval;

import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import vn.softdreams.materialmatchingservice.domain.Candidate;
import vn.softdreams.materialmatchingservice.domain.MaterialGoodsCandidateRow;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;
import vn.softdreams.materialmatchingservice.query.QueryNormalizer;

/** Muc 12.2: exact match sau normalize - Phase 1 lam bang so sanh chuoi Java, khong phai ES term query. */
@Component
public class ExactRetriever implements CandidateRetriever {

    @Autowired
    private QueryNormalizer queryNormalizer;

    @Override
    public List<Candidate> retrieve(QueryFeatures query, List<MaterialGoodsCandidateRow> pool) {
        List<Candidate> results = new ArrayList<>();
        for (MaterialGoodsCandidateRow row : pool) {
            String candidateNameKey = queryNormalizer.toLexicalKey(row.getMaterialGoodsName());
            String candidateCodeKey = queryNormalizer.toLexicalKey(row.getMaterialGoodsCode());
            if (candidateNameKey.equals(query.getLexicalKey()) || candidateCodeKey.equals(query.getLexicalKey())) {
                results.add(new Candidate(row.getId(), row.getMaterialGoodsCode(), row.getMaterialGoodsName(), 1.0, Candidate.Source.EXACT));
            }
        }
        return results;
    }
}
