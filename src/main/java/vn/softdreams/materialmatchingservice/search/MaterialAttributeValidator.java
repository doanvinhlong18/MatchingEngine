package vn.softdreams.materialmatchingservice.search;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.stereotype.Component;
import vn.softdreams.materialmatchingservice.query.AttributeExtractor;
import vn.softdreams.materialmatchingservice.query.MaterialAttributes;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;

@Component
public class MaterialAttributeValidator {
    private final AttributeExtractor extractor;
    private final MaterialSearchProperties properties;

    public MaterialAttributeValidator(AttributeExtractor extractor, MaterialSearchProperties properties) {
        this.extractor = extractor;
        this.properties = properties;
    }

    public AttributeValidationResult validate(QueryFeatures query, MaterialSearchDocument document) {
        AttributeValidationResult result = new AttributeValidationResult();
        MaterialAttributes left = query == null ? MaterialAttributes.empty() : query.getAttributes();
        MaterialAttributes right = extractor.extract(candidateText(document));

        hardIfDisjoint(result, "model_code", left.getModelCodes(), right.getModelCodes());
        if (!left.isColorWildcard() && !right.isColorWildcard()) {
            hardIfDisjoint(result, "color", left.getColors(), right.getColors());
        }
        hardIfDisjoint(result, "product_family", left.getProductFamilies(), right.getProductFamilies());
        hardIfDisjoint(result, "color_count", left.getColorCounts(), right.getColorCounts());
        left.getSpecifications().forEach((kind, values) -> {
            // Unqualified 2x10 can mean a pack count; do not treat it as a geometric contradiction.
            if (!kind.equals("dimensions:unspecified:2")) {
                hardIfDisjoint(result, "specification_" + kind, values,
                    right.getSpecifications().getOrDefault(kind, java.util.Collections.emptySet()));
            }
        });
        for (MaterialAttributes.MeasurementKind kind : MaterialAttributes.MeasurementKind.values()) {
            hardIfMeasurementsDisjoint(result, "measurement_" + kind.name().toLowerCase(),
                left.getMeasurements(kind), right.getMeasurements(kind));
        }
        softIfDisjoint(result, "piece_count", left.getPieceCounts(), right.getPieceCounts());
        softIfDisjoint(result, "feature", left.getFeatures(), right.getFeatures());
        double perConflict = Math.max(0d, properties.getAttributes().getSoftPenalty());
        double maximum = Math.max(0d, properties.getAttributes().getMaximumPenalty());
        result.setPenalty(Math.min(maximum, result.getSoftConflicts().size() * perConflict));
        return result;
    }

    private static String candidateText(MaterialSearchDocument document) {
        StringBuilder value = new StringBuilder(document.getMaterialGoodsName() == null ? "" : document.getMaterialGoodsName());
        for (MaterialSearchUnit unit : document.getUnits()) {
            if (unit.getUnitName() != null && !unit.getUnitName().isEmpty()) { value.append(" | ").append(unit.getUnitName()); }
        }
        return value.toString();
    }

    private static <T> void hardIfDisjoint(AttributeValidationResult result, String type, Collection<T> left, Collection<T> right) {
        if (!left.isEmpty() && !right.isEmpty() && disjoint(left, right)) { result.hardConflict(type); }
    }

    private static <T> void softIfDisjoint(AttributeValidationResult result, String type, Collection<T> left, Collection<T> right) {
        if (!left.isEmpty() && !right.isEmpty() && disjoint(left, right)) { result.softConflict(type); }
    }

    private static void hardIfMeasurementsDisjoint(AttributeValidationResult result, String type,
        Collection<BigDecimal> left, Collection<BigDecimal> right) {
        if (left.isEmpty() || right.isEmpty()) { return; }
        for (BigDecimal a : left) {
            for (BigDecimal b : right) { if (a.compareTo(b) == 0) { return; } }
        }
        result.hardConflict(type);
    }

    private static <T> boolean disjoint(Collection<T> left, Collection<T> right) {
        Set<T> copy = new LinkedHashSet<>(left);
        copy.retainAll(right);
        return copy.isEmpty();
    }
}
