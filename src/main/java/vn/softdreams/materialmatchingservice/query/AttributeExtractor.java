package vn.softdreams.materialmatchingservice.query;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Buoc 5 (material-goods-matching-plan.md muc 11): tach thuoc tinh ky thuat bang regex/rule don
 * gian - chi cac gia tri so+don vi de trich xuat chac chan (weight/volume/diameter). Trich xuat
 * brand/type can tu dien tra cuu rieng - nam ngoai pham vi Phase 1, thuoc Phase 5 "Attribute
 * Extraction nang cao".
 */
@Component
public class AttributeExtractor {

    private static final Pattern WEIGHT_PATTERN = Pattern.compile("(?i)(\\d+(?:[.,]\\d+)?(?:g|kg))\\b");
    private static final Pattern VOLUME_PATTERN = Pattern.compile("(?i)(\\d+(?:[.,]\\d+)?(?:ml|l))\\b");
    private static final Pattern DIAMETER_PATTERN = Pattern.compile("(?i)\\b(d\\d+)\\b");

    public Map<String, String> extract(String normalizedText) {
        Map<String, String> attributes = new LinkedHashMap<>();
        if (normalizedText == null || normalizedText.isEmpty()) {
            return attributes;
        }
        putFirstMatch(attributes, "weight", WEIGHT_PATTERN, normalizedText);
        putFirstMatch(attributes, "volume", VOLUME_PATTERN, normalizedText);
        putFirstMatch(attributes, "diameter", DIAMETER_PATTERN, normalizedText);
        return attributes;
    }

    private void putFirstMatch(Map<String, String> attributes, String key, Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        if (matcher.find()) {
            attributes.put(key, matcher.group(1).toLowerCase());
        }
    }
}
