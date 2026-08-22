package vn.softdreams.materialmatchingservice.search;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class LocalOnnxEmbeddingProviderTest {
    @Test
    void meanPoolingUsesAttentionMaskAndReturnsUnitVector() {
        float[][][] hidden = { { { 1f, 0f }, { 3f, 4f }, { 100f, 100f } } };
        List<float[]> result = LocalOnnxEmbeddingProvider.meanPoolAndNormalize(hidden, new long[] { 1, 1, 0 }, 3);
        assertThat(result).hasSize(1);
        assertThat(result.get(0)[0]).isCloseTo(0.70710677f, org.assertj.core.data.Offset.offset(0.00001f));
        assertThat(result.get(0)[1]).isCloseTo(0.70710677f, org.assertj.core.data.Offset.offset(0.00001f));
        double norm = Math.sqrt(result.get(0)[0] * result.get(0)[0] + result.get(0)[1] * result.get(0)[1]);
        assertThat(norm).isCloseTo(1d, org.assertj.core.data.Offset.offset(0.00001d));
    }

    @Test
    void preservesExpected384Dimensions() {
        float[][][] hidden = new float[1][2][384];
        java.util.Arrays.fill(hidden[0][0], 1f);
        java.util.Arrays.fill(hidden[0][1], 3f);
        float[] vector = LocalOnnxEmbeddingProvider.meanPoolAndNormalize(hidden, new long[] { 1, 1 }, 2).get(0);
        assertThat(vector).hasSize(384);
        double dot = 0d;
        for (float value : vector) { dot += value * value; }
        assertThat(Math.sqrt(dot)).isCloseTo(1d, org.assertj.core.data.Offset.offset(0.00001d));
    }
}
