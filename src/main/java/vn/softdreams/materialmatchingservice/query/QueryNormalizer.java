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
        // Hoa don thuc te co ca text NFD (dau to hop roi U+0300/0301/0309/0323) va ky tu dinh dang
        // vo hinh (soft hyphen U+00AD, zero-width). Neu khong NFC truoc, dau to hop (\p{M}) bi thay
        // bang dau cach va tach am tiet: "BÓP" -> "BO P", lam lexical khop nham "U BÒ".
        String composed = Normalizer.normalize(raw, Normalizer.Form.NFC).replaceAll("\\p{Cf}", " ");
        return composed.trim().replaceAll("[^\\p{L}\\p{M}\\p{N}.\\s]", " ").replaceAll("\\s+", " ").trim();
    }

    /**
     * Text dua vao embedding (ca query lan document): giu dau, NFC, chu thuong. e5 phan biet hoa/thuong
     * nen hoa don in HOA ("ỐC HƯƠNG CHÁY TỎI") cho vector khac han ban thuong va keo nhieu ve top-1.
     * Doi ham nay phai full reindex vi vector document cung phai tao lai bang cung quy tac.
     */
    public String toEmbeddingText(String raw) {
        return toSemanticText(raw).toLowerCase(Locale.ROOT);
    }

    /**
     * Tu ghep dau tien co noi dung cua mo ta (2 am tiet lien nhau, bo qua token chua chu so nhu ma,
     * so luong, quy cach). Tieng Viet dat tu chinh o dau cum danh tu: "ốc hương cháy tỏi" -> "ốc hương",
     * "ba rọi kho đậu hủ" -> "ba rọi". Tra ve null neu khong co am tiet nao; 1 am tiet neu chi co 1.
     */
    public String headPhrase(String text) {
        List<String> tokens = tokenize(text);
        int start = 0;
        while (start < tokens.size() && containsDigit(tokens.get(start))) { start++; }
        if (start >= tokens.size()) { return null; }
        if (start + 1 < tokens.size() && !containsDigit(tokens.get(start + 1))) {
            return tokens.get(start) + " " + tokens.get(start + 1);
        }
        return tokens.get(start);
    }

    private static boolean containsDigit(String token) {
        for (int i = 0; i < token.length(); i++) {
            if (Character.isDigit(token.charAt(i))) { return true; }
        }
        return false;
    }

    public String toUnaccentedLower(String text) {
        if (text == null) {
            return "";
        }
        // "đ/Đ" khong tach dau khi NFD nen phai map truoc; truoc day bi xoa han ("điện" -> "ien")
        // trong khi Elasticsearch asciifolding index thanh "dien".
        String mapped = text.replace('đ', 'd').replace('Đ', 'D');
        return Normalizer.normalize(mapped, Normalizer.Form.NFD).replaceAll("[^\\p{ASCII}]", "").toLowerCase(Locale.ROOT);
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
