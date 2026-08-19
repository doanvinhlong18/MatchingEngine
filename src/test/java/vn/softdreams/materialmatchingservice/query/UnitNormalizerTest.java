package vn.softdreams.materialmatchingservice.query;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class UnitNormalizerTest {

    private final UnitNormalizer normalizer = new UnitNormalizer();

    @Test
    void normalize_convertsLitersToMilliliters() {
        assertThat(normalizer.normalize("nuoc lavie 0.5l")).isEqualTo("nuoc lavie 500ml");
    }

    @Test
    void normalize_convertsKilogramsToGrams() {
        assertThat(normalizer.normalize("xi mang 1 kg")).isEqualTo("xi mang 1000g");
    }

    @Test
    void normalize_convertsPhiNotationToD() {
        assertThat(normalizer.normalize("thep hoa phat phi 10")).isEqualTo("thep hoa phat D10");
    }

    @Test
    void normalize_leavesUnrelatedTextUnchanged() {
        assertThat(normalizer.normalize("xi mang ha tien pcb40")).isEqualTo("xi mang ha tien pcb40");
    }
}
