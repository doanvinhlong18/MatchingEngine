package vn.softdreams.materialmatchingservice.query;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Conservative request-time attribute extraction. Missing attributes never imply a conflict; values
 * are only emitted when a rule has explicit evidence in the text.
 */
@Component
public class AttributeExtractor {

    private static final Pattern MEASUREMENT_PATTERN = Pattern.compile("(?i)\\b(\\d+(?:[.,]\\d+)?)\\s*(kg|g|ml|l|mm|cm|m)\\b");
    private static final Pattern DIAMETER_PATTERN = Pattern.compile("(?i)\\b(?:d|phi)\\s*(\\d+(?:[.,]\\d+)?)\\b");
    private static final Pattern COLOR_COUNT_PATTERN = Pattern.compile("(?i)\\b(\\d{1,3})\\s*mau\\b");
    private static final Pattern PIECE_COUNT_PATTERN = Pattern.compile("(?i)\\b(\\d{1,5})\\s*(?:cai|chiec|pcs?|c)\\b");
    private static final Pattern MODEL_CODE_PATTERN = Pattern.compile(
        "(?i)(?<![a-z0-9])(?=[a-z0-9./-]*[a-z])(?=[a-z0-9./-]*\\d)[a-z0-9]+(?:[./-][a-z0-9]+)*(?![a-z0-9])");
    private static final Pattern LABELED_MODEL_PATTERN = Pattern.compile(
        "(?i)\\b(?:ma|model|sku)\\s*[:#-]?\\s*([a-z0-9]+(?:[./-][a-z0-9]+)*)\\b");
    private static final Pattern LEADING_MODEL_PATTERN = Pattern.compile(
        "(?i)^([a-z0-9]+(?:[./-][a-z0-9]+)*)\\b");
    private static final Map<String, String> COLORS = colors();
    private static final Pattern DIMENSIONS = Pattern.compile(
        "(?i)(?<![a-z0-9])(\\d+(?:[.,]\\d+)?(?:\\s*x\\s*\\d+(?:[.,]\\d+)?){1,3})(?:\\s*(mm|cm))?(?![a-z0-9])");
    private static final Pattern TYRE_SIZE = Pattern.compile("(?<![a-z0-9])(\\d{2,3}/\\d{2,3}-\\d{1,2})(?![a-z0-9])");

    public MaterialAttributes extract(String text) {
        MaterialAttributes attributes = new MaterialAttributes();
        if (text == null || text.trim().isEmpty()) {
            return attributes;
        }
        String normalized = normalize(text);
        extractMeasurements(attributes, normalized);
        extractCounts(attributes, normalized);
        extractColors(attributes, normalized);
        extractFamilies(attributes, normalized);
        extractFeatures(attributes, normalized);
        extractModelCodes(attributes, normalized);
        extractSpecifications(attributes, normalized);
        return attributes;
    }

    /** Lightweight identity lookup used when ordering a candidate pool. */
    public java.util.Set<String> modelCodes(String text) {
        MaterialAttributes attributes = new MaterialAttributes();
        if (text != null && !text.trim().isEmpty()) { extractModelCodes(attributes, normalize(text)); }
        return attributes.getModelCodes();
    }

    private void extractSpecifications(MaterialAttributes attributes, String text) {
        Matcher tyre = TYRE_SIZE.matcher(text);
        while (tyre.find()) { attributes.addSpecification("tyre", tyre.group(1)); }
        Matcher dimensions = DIMENSIONS.matcher(text);
        while (dimensions.find()) {
            String[] pieces = dimensions.group(1).split("\\s*x\\s*");
            String unit = dimensions.group(2);
            BigDecimal scale = "cm".equalsIgnoreCase(unit) ? BigDecimal.TEN : BigDecimal.ONE;
            String value = Arrays.stream(pieces).map(v -> decimal(v).multiply(scale).stripTrailingZeros().toPlainString())
                .collect(java.util.stream.Collectors.joining("x"));
            attributes.addSpecification("dimensions:" + (unit == null ? "unspecified" : "mm") + ":" + pieces.length, value);
        }
    }

    private void extractModelCodes(MaterialAttributes attributes, String text) {
        Matcher labeled = LABELED_MODEL_PATTERN.matcher(text);
        while (labeled.find()) { addModelCode(attributes, labeled.group(1), true); }
        Matcher leading = LEADING_MODEL_PATTERN.matcher(text);
        if (leading.find()) { addModelCode(attributes, leading.group(1), true); }
        Matcher codes = MODEL_CODE_PATTERN.matcher(text);
        while (codes.find()) {
            addModelCode(attributes, codes.group(), false);
        }
    }

    private static void addModelCode(MaterialAttributes attributes, String code, boolean explicitPosition) {
        if (code == null) { return; }
        String value = code.toLowerCase(Locale.ROOT);
        if (value.matches("\\d+(?:[.,]\\d+)?(?:kg|g|mg|mcg|ml|l|mm|cm|m|pcs?|c|gsm|pr|v|w|ah|mah)") ||
            value.matches("(?:h|v|c|b|ch|t)/\\d+(?:v|g|chai|vien)?") ||
            value.matches("\\d+(?:x\\d+)+(?:mm|cm|m)?")) { return; }
        boolean plausible = value.length() >= 3 && value.matches(".*[a-z].*") && value.matches(".*\\d.*") ||
            explicitPosition && value.matches("\\d{4,}");
        if (plausible && !value.matches("d\\d+") && !value.matches("phi-?\\d+")) {
            attributes.addModelCode(value);
        }
    }

    private void extractMeasurements(MaterialAttributes attributes, String text) {
        Matcher matcher = MEASUREMENT_PATTERN.matcher(text);
        while (matcher.find()) {
            BigDecimal number = decimal(matcher.group(1));
            String unit = matcher.group(2).toLowerCase(Locale.ROOT);
            switch (unit) {
                case "kg": attributes.addMeasurement(MaterialAttributes.MeasurementKind.MASS_G, number.multiply(BigDecimal.valueOf(1000))); break;
                case "g": attributes.addMeasurement(MaterialAttributes.MeasurementKind.MASS_G, number); break;
                case "l": attributes.addMeasurement(MaterialAttributes.MeasurementKind.VOLUME_ML, number.multiply(BigDecimal.valueOf(1000))); break;
                case "ml": attributes.addMeasurement(MaterialAttributes.MeasurementKind.VOLUME_ML, number); break;
                case "m": attributes.addMeasurement(MaterialAttributes.MeasurementKind.LENGTH_MM, number.multiply(BigDecimal.valueOf(1000))); break;
                case "cm": attributes.addMeasurement(MaterialAttributes.MeasurementKind.LENGTH_MM, number.multiply(BigDecimal.TEN)); break;
                case "mm":
                    attributes.addMeasurement(number.compareTo(BigDecimal.valueOf(5)) <= 0
                        ? MaterialAttributes.MeasurementKind.TIP_MM : MaterialAttributes.MeasurementKind.LENGTH_MM, number);
                    break;
                default: break;
            }
        }
        Matcher diameter = DIAMETER_PATTERN.matcher(text);
        while (diameter.find()) {
            attributes.addMeasurement(MaterialAttributes.MeasurementKind.DIAMETER_MM, decimal(diameter.group(1)));
        }
    }

    private void extractCounts(MaterialAttributes attributes, String text) {
        Matcher colors = COLOR_COUNT_PATTERN.matcher(text);
        while (colors.find()) { attributes.addColorCount(Integer.parseInt(colors.group(1))); }
        Matcher pieces = PIECE_COUNT_PATTERN.matcher(text);
        while (pieces.find()) { attributes.addPieceCount(Integer.parseInt(pieces.group(1))); }
    }

    private void extractColors(MaterialAttributes attributes, String text) {
        if (text.contains("mau lan") || text.contains("nhieu mau") || text.contains("da mau")) {
            attributes.setColorWildcard(true);
        }
        boolean specificBlue = containsPhrase(text, "xanh duong") || containsPhrase(text, "lam");
        boolean specificGreen = containsPhrase(text, "xanh la") || containsPhrase(text, "luc");
        if (specificBlue) { attributes.addColor("xanh_duong"); }
        if (specificGreen) { attributes.addColor("xanh_la"); }
        for (Map.Entry<String, String> color : COLORS.entrySet()) {
            if (color.getKey().equals("bac") && containsPhrase(text, "bac dan")) { continue; }
            if ((color.getKey().equals("xanh") && (specificBlue || specificGreen)) ||
                color.getKey().equals("xanh duong") || color.getKey().equals("xanh la") ||
                color.getKey().equals("lam") || color.getKey().equals("luc")) { continue; }
            if (containsPhrase(text, color.getKey())) { attributes.addColor(color.getValue()); }
        }
    }

    private void extractFamilies(MaterialAttributes attributes, String text) {
        boolean sharpener = matches(text, "(?:got(?:\\s+but)?\\s+chi|chuot\\s+but\\s+chi)");
        if (sharpener) { attributes.addProductFamily(MaterialAttributes.ProductFamily.SHARPENER); }
        if (matches(text, "(?:but|viet)\\s+gel")) { attributes.addProductFamily(MaterialAttributes.ProductFamily.GEL); }
        if (matches(text, "(?:but|viet)\\s+bi")) { attributes.addProductFamily(MaterialAttributes.ProductFamily.BALLPOINT); }
        if (!sharpener && matches(text, "(?:but|viet)\\s+chi")) { attributes.addProductFamily(MaterialAttributes.ProductFamily.PENCIL); }
        if (matches(text, "(?:but|viet)\\s+may")) { attributes.addProductFamily(MaterialAttributes.ProductFamily.FOUNTAIN); }
        if (matches(text, "(?:but|viet)\\s+sap")) { attributes.addProductFamily(MaterialAttributes.ProductFamily.CRAYON); }
        if (matches(text, "(?:but|viet)\\s+(?:long|da quang|highlight)")) { attributes.addProductFamily(MaterialAttributes.ProductFamily.MARKER); }
        if (matches(text, "(?:tay|gom)(?:\\s+but)?")) { attributes.addProductFamily(MaterialAttributes.ProductFamily.ERASER); }
        if (!matches(text, "vo\\s+xe") && matches(text, "(?:vo|so)(?:\\s+lo xo)?")) { attributes.addProductFamily(MaterialAttributes.ProductFamily.NOTEBOOK); }
        if (matches(text, "giay\\s+(?:note|ghi chu)")) { attributes.addProductFamily(MaterialAttributes.ProductFamily.NOTE_PAPER); }
        if (matches(text, "(?:keo dan|ho kho)")) { attributes.addProductFamily(MaterialAttributes.ProductFamily.GLUE); }
        if (matches(text, "(?:bam kim|dap ghim)")) { attributes.addProductFamily(MaterialAttributes.ProductFamily.STAPLER); }
        if (matches(text, "bang\\s+keo")) { attributes.addProductFamily(MaterialAttributes.ProductFamily.TAPE); }
        if (matches(text, "(?:bop viet|tui dung but|hop but)")) { attributes.addProductFamily(MaterialAttributes.ProductFamily.PENCIL_CASE); }
        if (matches(text, "giay\\s+(?:in|photo|a[0-9])")) { attributes.addProductFamily(MaterialAttributes.ProductFamily.PAPER); }
        if (matches(text, "(?:ghim giay|kep giay)")) { attributes.addProductFamily(MaterialAttributes.ProductFamily.CLIP); }
        if (matches(text, "thuoc\\s+(?:thang|ke)")) { attributes.addProductFamily(MaterialAttributes.ProductFamily.RULER); }
        if (matches(text, "luoi dao")) { attributes.addProductFamily(MaterialAttributes.ProductFamily.BLADE); }
        if (matches(text, "bugi")) { attributes.addProductFamily(MaterialAttributes.ProductFamily.SPARK_PLUG); }
        if (matches(text, "(?:vong bi|bac dan)")) { attributes.addProductFamily(MaterialAttributes.ProductFamily.BEARING); }
        if (matches(text, "(?:ac quy|binh dien)")) { attributes.addProductFamily(MaterialAttributes.ProductFamily.BATTERY); }
        if (matches(text, "(?:lop|vo xe)")) { attributes.addProductFamily(MaterialAttributes.ProductFamily.TYRE); }
        if (matches(text, "(?:bo thang|ma phanh)")) { attributes.addProductFamily(MaterialAttributes.ProductFamily.BRAKE_PAD); }
    }

    private void extractFeatures(MaterialAttributes attributes, String text) {
        List<String> phrases = Arrays.asList("bam", "xoa duoc", "kim", "acrylic", "da quang", "luc giac",
            "rua duoc", "silicon", "trong suot", "co nho", "co lon");
        for (String phrase : phrases) { if (containsPhrase(text, phrase)) { attributes.addFeature(phrase); } }
        if (matches(text, "\\b[2-9]b\\b")) { attributes.addFeature(first(text, Pattern.compile("\\b[2-9]b\\b"))); }
    }

    private static boolean matches(String text, String regex) { return Pattern.compile("(?i)\\b" + regex + "\\b").matcher(text).find(); }
    private static boolean containsPhrase(String text, String phrase) { return matches(text, Pattern.quote(phrase)); }
    private static String first(String text, Pattern pattern) { Matcher matcher = pattern.matcher(text); return matcher.find() ? matcher.group() : ""; }
    private static BigDecimal decimal(String value) { return new BigDecimal(value.replace(',', '.')).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros(); }
    private static String normalize(String value) {
        // Split an ASCII item code from an attached Vietnamese word before accents are lost.
        // Do not trim ASCII technical suffixes such as -WIFI or -ULTRA by their length.
        String separated = Normalizer.normalize(value, Normalizer.Form.NFC)
            .replaceAll("(?i)([a-z0-9]+)-(?=[\\p{L}]*[\\p{L}&&[^\\p{ASCII}]])", "$1 ");
        String decomposed = Normalizer.normalize(separated.toLowerCase(Locale.ROOT).replace('đ', 'd').replace('×', 'x'), Normalizer.Form.NFD);
        return decomposed.replaceAll("\\p{M}+", "").replaceAll("[^a-z0-9.,/-]+", " ").replaceAll("\\s+", " ").trim();
    }
    private static Map<String, String> colors() {
        Map<String, String> value = new LinkedHashMap<>();
        value.put("xanh duong", "xanh_duong"); value.put("xanh la", "xanh_la"); value.put("xanh", "xanh");
        value.put("den", "den"); value.put("do", "do"); value.put("tim", "tim"); value.put("hong", "hong");
        value.put("vang", "vang"); value.put("trang", "trang"); value.put("bac", "bac"); value.put("nau", "nau");
        value.put("cam", "cam"); value.put("lam", "xanh_duong"); value.put("luc", "xanh_la");
        return value;
    }

    /** Compatibility view for old diagnostics; ranking uses {@link MaterialAttributes}. */
    public Map<String, String> extractLegacy(String text) {
        MaterialAttributes typed = extract(text);
        Map<String, String> value = new LinkedHashMap<>();
        if (!typed.getModelCodes().isEmpty()) { value.put("modelCode", typed.getModelCodes().iterator().next()); }
        if (!typed.getColors().isEmpty()) { value.put("color", typed.getColors().iterator().next()); }
        if (typed.isColorWildcard()) { value.put("colorWildcard", "true"); }
        return value;
    }
}
