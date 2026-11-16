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
    void decomposedNfdInput_isComposedBeforePunctuationStripping() {
        // Request thuc te: "BÓP" gui duoi dang B O U+0301 P (NFD)
        String nfd = "DỤNG CỤ NÂNG GẠCH BÓP TAY FQ-08";
        assertThat(normalizer.toSemanticText(nfd)).isEqualTo("DỤNG CỤ NÂNG GẠCH BÓP TAY FQ 08");
        assertThat(normalizer.toLexicalKey(nfd)).isEqualTo("DUNG CU NANG GACH BOP TAY FQ 08");
    }

    @Test
    void dStroke_isFoldedToD_notDropped() {
        assertThat(normalizer.toUnaccentedLower("Động cơ điện")).isEqualTo("dong co dien");
        assertThat(normalizer.toLexicalKey("Đã giảm 72 đồng")).isEqualTo("DA GIAM 72 DONG");
    }

    @Test
    void invisibleFormatCharacters_areRemoved() {
        // soft hyphen trong hoa don dong vai tro dau phan cach ("220V­1500W")
        assertThat(normalizer.toSemanticText("220V­1500W")).isEqualTo("220V 1500W");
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

    @Test
    void toEmbeddingText_lowercasesButKeepsAccents() {
        assertThat(normalizer.toEmbeddingText("ỐC HƯƠNG CHÁY TỎI")).isEqualTo("ốc hương cháy tỏi");
        assertThat(normalizer.toEmbeddingText("Ốc hương cháy tỏi")).isEqualTo(normalizer.toEmbeddingText("ỐC HƯƠNG CHÁY TỎI"));
    }

    @Test
    void headPhrase_isFirstTwoContentSyllables() {
        assertThat(normalizer.headPhrase("ốc hương cháy tỏi")).isEqualTo("ốc hương");
        assertThat(normalizer.headPhrase("ba rọi kho đậu hủ")).isEqualTo("ba rọi");
        assertThat(normalizer.headPhrase("20444 thuốc lá điếu")).isEqualTo("thuốc lá");
        assertThat(normalizer.headPhrase("pcb40 xi măng")).isEqualTo("xi măng");
        assertThat(normalizer.headPhrase("kẹp 300a")).isEqualTo("kẹp");
        assertThat(normalizer.headPhrase("12345")).isNull();
        assertThat(normalizer.headPhrase("")).isNull();
    }
}
