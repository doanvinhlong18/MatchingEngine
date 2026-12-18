package vn.softdreams.materialmatchingservice.search;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Collections;
import org.junit.jupiter.api.Test;
import vn.softdreams.materialmatchingservice.query.AttributeExtractor;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;

class MaterialAttributeValidatorTest {
    @Test
    void rejectsKnownModelAndTyreSizeContradictionsWithoutGuessingMissingValues() {
        assertThat(validator.validate(query("Bugi CPR6EA-9"), document("Bugi CPR8EA")).getHardConflicts()).contains("model_code");
        assertThat(validator.validate(query("Lốp 80/90-14"), document("Lốp 90/90-14")).getHardConflicts())
            .contains("specification_tyre");
        assertThat(validator.validate(query("Phớt 21x37x7"), document("Phớt 21x37x8")).isHardRejected()).isTrue();
        assertThat(validator.validate(query("Phớt 21x37x7"), document("Phớt")).isHardRejected()).isFalse();
        assertThat(validator.validate(query("Hộp 2x10"), document("Hộp 10x2")).isHardRejected()).isFalse();
        assertThat(validator.validate(query("Vòng bi NTN"), document("Bút bi gel E129")).getHardConflicts()).contains("product_family");
    }

    private final AttributeExtractor extractor = new AttributeExtractor();
    private final MaterialSearchProperties properties = new MaterialSearchProperties();
    private final MaterialAttributeValidator validator = new MaterialAttributeValidator(extractor, properties);

    @Test
    void hardRejectsOnlyAttributesKnownOnBothSides() {
        AttributeValidationResult result = validator.validate(query("B\u00fat gel FL-08 m\u00e0u \u0111\u1ecf 0,5 mm"),
            document("B\u00fat bi FL-09 m\u00e0u xanh 0,7 mm"));

        assertThat(result.isHardRejected()).isTrue();
        assertThat(result.getHardConflicts()).contains("model_code", "color", "product_family", "measurement_tip_mm");
        assertThat(validator.validate(query("B\u00fat gel FL-08 m\u00e0u \u0111\u1ecf 0,5 mm"), document("B\u00fat")).isHardRejected()).isFalse();
    }

    @Test
    void mixedColorIsWildcard() {
        assertThat(validator.validate(query("B\u00fat m\u00e0u l\u1eabn"), document("B\u00fat m\u00e0u xanh")).isHardRejected()).isFalse();
        assertThat(validator.validate(query("B\u00fat m\u00e0u \u0111\u1ecf"), document("B\u00fat nhi\u1ec1u m\u00e0u")).isHardRejected()).isFalse();
    }

    @Test
    void packagingAndFeaturesUseCappedSoftPenalty() {
        properties.getAttributes().setSoftPenalty(0.05d);
        properties.getAttributes().setMaximumPenalty(0.08d);

        AttributeValidationResult result = validator.validate(query("B\u00fat b\u1ea5m 10 c\u00e1i"), document("B\u00fat kim 12 c\u00e1i"));

        assertThat(result.isHardRejected()).isFalse();
        assertThat(result.getSoftConflicts()).containsExactlyInAnyOrder("piece_count", "feature");
        assertThat(result.getPenalty()).isEqualTo(0.08d);
    }

    @Test
    void rejectsSharpenerForPencilQuery() {
        AttributeValidationResult result = validator.validate(query("But chi"), document("Got but chi Deli katuri"));

        assertThat(result.isHardRejected()).isTrue();
        assertThat(result.getHardConflicts()).contains("product_family");
    }

    private QueryFeatures query(String text) {
        return new QueryFeatures(text, text, text, text, Collections.emptyList(), extractor.extract(text));
    }

    private MaterialSearchDocument document(String name) {
        MaterialSearchDocument value = new MaterialSearchDocument();
        value.setMaterialGoodsName(name); value.setUnits(Collections.emptyList());
        return value;
    }
}
