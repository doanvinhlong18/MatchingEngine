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

class TokenSetRetrieverTest {

    private final QueryNormalizer normalizer = new QueryNormalizer();
    private final TokenSetRetriever retriever = newRetriever();

    // material-goods-matching-plan.md muc 4, Case 4: cung token nhung khac thu tu.
    @Test
    void retrieve_matchesSameTokensRegardlessOfOrder() {
        UUID materialGoodsId = UUID.randomUUID();
        MaterialGoodsCandidateRow candidate = new MaterialGoodsCandidateRow(materialGoodsId, "VT005", "PCB40 50kg xi măng Hà Tiên");
        QueryFeatures query = queryFeaturesFor("Xi măng Hà Tiên PCB40 50kg");

        List<Candidate> results = retriever.retrieve(query, List.of(candidate));

        assertThat(results).hasSize(1);
        assertThat(results.get(0).getMaterialGoodsId()).isEqualTo(materialGoodsId);
        assertThat(results.get(0).getScore()).isEqualTo(1.0);
        assertThat(results.get(0).getSource()).isEqualTo(Candidate.Source.TOKEN_SET);
    }

    @Test
    void retrieve_noOverlap_keepsCandidateWithZeroScoreForTopKRanking() {
        MaterialGoodsCandidateRow candidate = new MaterialGoodsCandidateRow(UUID.randomUUID(), "VT999", "San pham hoan toan khac");
        QueryFeatures query = queryFeaturesFor("Xi măng Hà Tiên PCB40 50kg");

        List<Candidate> results = retriever.retrieve(query, List.of(candidate));

        assertThat(results).hasSize(1);
        assertThat(results.get(0).getScore()).isZero();
    }

    private QueryFeatures queryFeaturesFor(String rawText) {
        String unaccentedLower = normalizer.toUnaccentedLower(normalizer.toSemanticText(rawText));
        List<String> tokens = normalizer.tokenize(unaccentedLower);
        String lexicalKey = unaccentedLower.toUpperCase();
        return new QueryFeatures(rawText, rawText, lexicalKey, tokens, Map.of());
    }

    private TokenSetRetriever newRetriever() {
        TokenSetRetriever r = new TokenSetRetriever();
        ReflectionTestUtils.setField(r, "queryNormalizer", new QueryNormalizer());
        return r;
    }
}
