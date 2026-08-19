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

class ExactRetrieverTest {

    private final QueryNormalizer normalizer = new QueryNormalizer();
    private final ExactRetriever retriever = newRetriever();

    @Test
    void retrieve_exactNormalizedMatch_scoresOne() {
        UUID materialGoodsId = UUID.randomUUID();
        MaterialGoodsCandidateRow candidate = new MaterialGoodsCandidateRow(materialGoodsId, "VT005", "Xi măng Hà Tiên PCB40 50kg");
        QueryFeatures query = queryFeaturesFor("xi măng hà tiên PCB40 50kg");

        List<Candidate> results = retriever.retrieve(query, List.of(candidate));

        assertThat(results).hasSize(1);
        assertThat(results.get(0).getScore()).isEqualTo(1.0);
        assertThat(results.get(0).getSource()).isEqualTo(Candidate.Source.EXACT);
    }

    @Test
    void retrieve_differentName_noMatch() {
        MaterialGoodsCandidateRow candidate = new MaterialGoodsCandidateRow(UUID.randomUUID(), "VT006", "Thep Hoa Phat D10");
        QueryFeatures query = queryFeaturesFor("Xi mang Ha Tien PCB40 50kg");

        assertThat(retriever.retrieve(query, List.of(candidate))).isEmpty();
    }

    private QueryFeatures queryFeaturesFor(String rawText) {
        String lexicalKey = normalizer.toLexicalKey(rawText);
        return new QueryFeatures(rawText, rawText, lexicalKey, normalizer.tokenize(lexicalKey), Map.of());
    }

    private ExactRetriever newRetriever() {
        ExactRetriever r = new ExactRetriever();
        ReflectionTestUtils.setField(r, "queryNormalizer", new QueryNormalizer());
        return r;
    }
}
