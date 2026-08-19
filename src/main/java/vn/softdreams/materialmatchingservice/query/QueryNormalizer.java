package vn.softdreams.materialmatchingservice.query;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Buoc 1 (material-goods-matching-plan.md muc 11): lowercase, bo dau cau khong can thiet, gop
 * khoang trang thua, giu ca 2 dang bieu dien - semanticText (con dau, danh cho embedding o Phase
 * 2+) va mot dang khong dau/lowercase dung lam viec trung gian cho AliasExpander/UnitNormalizer
 * (khop voi vi du minh hoa cua muc 11: "pcb40 xi mang ha tien bao 50kg"). toLexicalKey() dung
 * convention da co san trong codebase (SyncInvoiceServiceImpl/MaterialGoodsServiceImpl.
 * normalizeString): NFD normalize + strip non-ASCII + UPPERCASE - danh cho candidate MaterialGoods
 * (khong qua alias/unit step, chi can normalize thuan tuy de so sanh).
 */
@Component
public class QueryNormalizer {

    public String toSemanticText(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.trim().replaceAll("[^\\p{L}\\p{N}.\\s]", " ").replaceAll("\\s+", " ").trim();
    }

    public String toUnaccentedLower(String text) {
        if (text == null) {
            return "";
        }
        return Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("[^\\p{ASCII}]", "").toLowerCase(Locale.ROOT);
    }

    public String toLexicalKey(String raw) {
        return toUnaccentedLower(toSemanticText(raw)).toUpperCase(Locale.ROOT);
    }

    /** Buoc 4: tokenize - dung chung cho ca query da qua AliasExpand/UnitNormalize lan candidate name tho. */
    public List<String> tokenize(String text) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        return Arrays.stream(text.trim().toLowerCase(Locale.ROOT).split("\\s+")).filter(token -> !token.isEmpty()).collect(Collectors.toList());
    }
}
