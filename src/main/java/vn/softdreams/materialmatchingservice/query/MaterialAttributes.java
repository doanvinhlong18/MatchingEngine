package vn.softdreams.materialmatchingservice.query;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

public class MaterialAttributes {
    public enum MeasurementKind { MASS_G, VOLUME_ML, LENGTH_MM, TIP_MM, DIAMETER_MM }
    public enum ProductFamily {
        BALLPOINT, GEL, PENCIL, FOUNTAIN, CRAYON, MARKER,
        ERASER, NOTEBOOK, NOTE_PAPER, GLUE, STAPLER, TAPE,
        PENCIL_CASE, PAPER, CLIP, SHARPENER, RULER, BLADE,
        SPARK_PLUG, BEARING, BATTERY, TYRE, BRAKE_PAD
    }

    private final Set<String> modelCodes = new LinkedHashSet<>();
    private final Set<String> colors = new LinkedHashSet<>();
    private final Map<MeasurementKind, Set<BigDecimal>> measurements = new EnumMap<>(MeasurementKind.class);
    private final Set<Integer> colorCounts = new LinkedHashSet<>();
    private final Set<Integer> pieceCounts = new LinkedHashSet<>();
    private final Set<ProductFamily> productFamilies = new LinkedHashSet<>();
    private final Set<String> features = new LinkedHashSet<>();
    private final Map<String, Set<String>> specifications = new java.util.LinkedHashMap<>();
    private boolean colorWildcard;

    public static MaterialAttributes empty() { return new MaterialAttributes(); }

    public void addModelCode(String value) { if (value != null && !value.isEmpty()) { modelCodes.add(value.toUpperCase()); } }
    public void addColor(String value) { if (value != null && !value.isEmpty()) { colors.add(value); } }
    public void addMeasurement(MeasurementKind kind, BigDecimal value) {
        if (kind != null && value != null) {
            measurements.computeIfAbsent(kind, ignored -> new LinkedHashSet<>()).add(value.stripTrailingZeros());
        }
    }
    public void addColorCount(int value) { if (value > 0) { colorCounts.add(value); } }
    public void addPieceCount(int value) { if (value > 0) { pieceCounts.add(value); } }
    public void addProductFamily(ProductFamily value) { if (value != null) { productFamilies.add(value); } }
    public void addFeature(String value) { if (value != null && !value.isEmpty()) { features.add(value); } }
    public void setColorWildcard(boolean colorWildcard) { this.colorWildcard = colorWildcard; }
    public void addSpecification(String kind, String value) {
        specifications.computeIfAbsent(kind, ignored -> new LinkedHashSet<>()).add(value);
    }
    public Map<String, Set<String>> getSpecifications() {
        Map<String, Set<String>> result = new java.util.LinkedHashMap<>();
        specifications.forEach((key, value) -> result.put(key, Collections.unmodifiableSet(value)));
        return Collections.unmodifiableMap(result);
    }

    public Set<String> getModelCodes() { return Collections.unmodifiableSet(modelCodes); }
    public Set<String> getColors() { return Collections.unmodifiableSet(colors); }
    public Set<BigDecimal> getMeasurements(MeasurementKind kind) {
        return Collections.unmodifiableSet(measurements.getOrDefault(kind, Collections.emptySet()));
    }
    public Set<Integer> getColorCounts() { return Collections.unmodifiableSet(colorCounts); }
    public Set<Integer> getPieceCounts() { return Collections.unmodifiableSet(pieceCounts); }
    public Set<ProductFamily> getProductFamilies() { return Collections.unmodifiableSet(productFamilies); }
    public Set<String> getFeatures() { return Collections.unmodifiableSet(features); }
    public boolean isColorWildcard() { return colorWildcard; }
    public boolean isEmpty() {
        return modelCodes.isEmpty() && colors.isEmpty() && measurements.isEmpty() && colorCounts.isEmpty() &&
            pieceCounts.isEmpty() && productFamilies.isEmpty() && features.isEmpty() && specifications.isEmpty() && !colorWildcard;
    }
}
