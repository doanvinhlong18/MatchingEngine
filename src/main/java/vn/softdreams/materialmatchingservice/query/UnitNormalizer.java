package vn.softdreams.materialmatchingservice.query;

import java.math.BigDecimal;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Buoc 3 (material-goods-matching-plan.md muc 11): chuan hoa don vi/so do - regex, khong day du
 * moi truong hop (mo rong dan khi gap case thuc te moi). Vi du: "0.5L" -> "500ml", "1 kg" ->
 * "1000g", "phi 10" -> "D10". Chay SAU AliasExpander - alias dictionary (muc 8.4) xu ly cac cum
 * cu the da biet truoc (VD "PHI 10"), regex o day xu ly truong hop tong quat chua co trong tu
 * dien.
 */
@Component
public class UnitNormalizer {

    private static final Pattern LITER_PATTERN = Pattern.compile("(?i)(\\d+(?:[.,]\\d+)?)\\s*l\\b");
    private static final Pattern KILOGRAM_PATTERN = Pattern.compile("(?i)(\\d+(?:[.,]\\d+)?)\\s*kg\\b");
    private static final Pattern PHI_PATTERN = Pattern.compile("(?i)\\bphi\\s*(\\d+)\\b");

    public String normalize(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String result = text;
        result = replaceWithScaledUnit(result, LITER_PATTERN, 1000, "ml");
        result = replaceWithScaledUnit(result, KILOGRAM_PATTERN, 1000, "g");
        result = replaceAll(result, PHI_PATTERN, "D$1");
        return result;
    }

    private String replaceWithScaledUnit(String text, Pattern pattern, int scale, String unitSuffix) {
        Matcher matcher = pattern.matcher(text);
        StringBuilder sb = new StringBuilder();
        int lastEnd = 0;
        while (matcher.find()) {
            sb.append(text, lastEnd, matcher.start());
            BigDecimal value = new BigDecimal(matcher.group(1).replace(",", "."));
            BigDecimal scaled = value.multiply(BigDecimal.valueOf(scale));
            sb.append(scaled.stripTrailingZeros().toPlainString()).append(unitSuffix);
            lastEnd = matcher.end();
        }
        sb.append(text.substring(lastEnd));
        return sb.toString();
    }

    private String replaceAll(String text, Pattern pattern, String replacement) {
        return pattern.matcher(text).replaceAll(replacement);
    }
}
