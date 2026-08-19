package vn.softdreams.materialmatchingservice.retrieval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import vn.softdreams.materialmatchingservice.domain.Candidate;
import vn.softdreams.materialmatchingservice.domain.MaterialGoodsCandidateRow;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;
import vn.softdreams.materialmatchingservice.query.QueryNormalizer;

class FuzzyRetrieverTest {

    private final QueryNormalizer normalizer = new QueryNormalizer();
    private final FuzzyRetriever retriever = newRetriever();

    // material-goods-matching-plan.md muc 4, Case 7: typo ("ha tin" vs "ha tien").
    @Test
    void retrieve_toleratesSingleCharacterTypo() {
        UUID materialGoodsId = UUID.randomUUID();
        MaterialGoodsCandidateRow candidate = new MaterialGoodsCandidateRow(materialGoodsId, "VT001", "ha tien");
        QueryFeatures query = queryFeaturesFor("ha tin");

        List<Candidate> results = retriever.retrieve(query, List.of(candidate));

        assertThat(results).hasSize(1);
        assertThat(results.get(0).getMaterialGoodsId()).isEqualTo(materialGoodsId);
        assertThat(results.get(0).getScore()).isGreaterThanOrEqualTo(0.7);
        assertThat(results.get(0).getSource()).isEqualTo(Candidate.Source.FUZZY);
    }

    @Test
    void retrieve_completelyDifferentText_keepsCandidateForTopKRanking() {
        MaterialGoodsCandidateRow candidate = new MaterialGoodsCandidateRow(UUID.randomUUID(), "VT002", "san pham khong lien quan gi ca");
        QueryFeatures query = queryFeaturesFor("ha tin");

        List<Candidate> results = retriever.retrieve(query, List.of(candidate));

        assertThat(results).hasSize(1);
        assertThat(results.get(0).getScore()).isLessThan(0.7);
    }

    private QueryFeatures queryFeaturesFor(String rawText) {
        String lexicalKey = normalizer.toLexicalKey(rawText);
        return new QueryFeatures(rawText, rawText, lexicalKey, normalizer.tokenize(lexicalKey), Map.of());
    }

    private FuzzyRetriever newRetriever() {
        FuzzyRetriever r = new FuzzyRetriever();
        ReflectionTestUtils.setField(r, "queryNormalizer", new QueryNormalizer());
        return r;
    }
}
