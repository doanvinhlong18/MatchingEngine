package vn.softdreams.materialmatchingservice.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class QueryNormalizerTest {

    private final QueryNormalizer normalizer = new QueryNormalizer();

    @Test
    void toSemanticText_collapsesWhitespaceAndPunctuation_keepsAccents() {
        assertThat(normalizer.toSemanticText("  Xi   măng - Hà Tiên,  PCB40   50kg  ")).isEqualTo("Xi măng Hà Tiên PCB40 50kg");
    }

    @Test
    void toUnaccentedLower_stripsVietnameseDiacritics() {
        assertThat(normalizer.toUnaccentedLower("Xi măng Hà Tiên")).isEqualTo("xi mang ha tien");
    }

    @Test
    void toLexicalKey_isUppercaseAndAccentFree() {
        assertThat(normalizer.toLexicalKey("Xi măng Hà Tiên PCB40 50kg")).isEqualTo("XI MANG HA TIEN PCB40 50KG");
    }

    @Test
    void tokenize_splitsOnWhitespaceAndLowercases() {
        assertThat(normalizer.tokenize("PCB40 xi mang HA TIEN")).isEqualTo(List.of("pcb40", "xi", "mang", "ha", "tien"));
    }

    @Test
    void tokenize_emptyInput_returnsEmptyList() {
        assertThat(normalizer.tokenize("")).isEmpty();
        assertThat(normalizer.tokenize(null)).isEmpty();
    }
}
