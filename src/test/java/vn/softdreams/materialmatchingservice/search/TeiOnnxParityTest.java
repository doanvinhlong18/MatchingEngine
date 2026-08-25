package vn.softdreams.materialmatchingservice.search;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "TEI_PARITY_ENABLED", matches = "true")
class TeiOnnxParityTest {
    private static final double MINIMUM_COSINE = 0.995d;

    @Test
    void teiMatchesPinnedOnnxBaselineForVietnameseQueriesAndPassages() {
        MaterialSearchProperties properties = new MaterialSearchProperties();
        properties.getEmbedding().setEndpoint(System.getenv().getOrDefault("TEI_PARITY_ENDPOINT", "http://localhost:8093"));
        properties.getEmbedding().setConcurrency(1);
        SimpleMeterRegistry metrics = new SimpleMeterRegistry();
        LocalOnnxEmbeddingProvider onnx = new LocalOnnxEmbeddingProvider(properties, metrics);
        TeiEmbeddingProvider tei = new TeiEmbeddingProvider(properties, new ObjectMapper(), metrics);
        List<String> samples = Arrays.asList(
            "Bút bi xanh Thiên Long",
            "0251_Dập ghim 10#_Màu lẫn E",
            "Xăng E10 RON95 Mức 3",
            "Máy in laser đa chức năng"
        );
        try {
            assertParity(onnx.embedQueries(samples), tei.embedQueries(samples));
            assertParity(onnx.embedPassages(samples), tei.embedPassages(samples));
        } finally {
            onnx.close();
            metrics.close();
        }
    }

    private static void assertParity(List<float[]> expected, List<float[]> actual) {
        assertThat(actual).hasSameSizeAs(expected);
        for (int i = 0; i < expected.size(); i++) {
            assertThat(actual.get(i)).hasSize(384);
            assertThat(cosine(expected.get(i), actual.get(i)))
                .as("cosine parity for vector %s", i)
                .isGreaterThanOrEqualTo(MINIMUM_COSINE);
        }
    }

    private static double cosine(float[] left, float[] right) {
        double dot = 0d;
        double leftNorm = 0d;
        double rightNorm = 0d;
        for (int i = 0; i < left.length; i++) {
            dot += left[i] * right[i];
            leftNorm += left[i] * left[i];
            rightNorm += right[i] * right[i];
        }
        return dot / (Math.sqrt(leftNorm) * Math.sqrt(rightNorm));
    }
}
