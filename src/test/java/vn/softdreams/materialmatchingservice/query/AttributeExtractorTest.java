package vn.softdreams.materialmatchingservice.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class AttributeExtractorTest {
    private final AttributeExtractor extractor = new AttributeExtractor();

    @Test
    void normalizesMeasurementsAndDecimalSeparators() {
        MaterialAttributes value = extractor.extract("1 kg 1,5 l 2 m 30 cm 0,5 mm phi 10");

        assertThat(value.getMeasurements(MaterialAttributes.MeasurementKind.MASS_G))
            .usingElementComparator(BigDecimal::compareTo).contains(new BigDecimal("1000"));
        assertThat(value.getMeasurements(MaterialAttributes.MeasurementKind.VOLUME_ML))
            .usingElementComparator(BigDecimal::compareTo).contains(new BigDecimal("1500"));
        assertThat(value.getMeasurements(MaterialAttributes.MeasurementKind.LENGTH_MM))
            .usingElementComparator(BigDecimal::compareTo).contains(new BigDecimal("2000"), new BigDecimal("300"));
        assertThat(value.getMeasurements(MaterialAttributes.MeasurementKind.TIP_MM))
            .usingElementComparator(BigDecimal::compareTo).contains(new BigDecimal("0.5"));
        assertThat(value.getMeasurements(MaterialAttributes.MeasurementKind.DIAMETER_MM))
            .usingElementComparator(BigDecimal::compareTo).contains(new BigDecimal("10"));
    }

    @Test
    void extractsTypedPenAttributesAndModel() {
        MaterialAttributes value = extractor.extract("B\u00fat gel b\u1ea5m FL-08 m\u00e0u \u0111\u1ecf 12 m\u00e0u 10 c\u00e1i x\u00f3a \u0111\u01b0\u1ee3c");

        assertThat(value.getModelCodes()).contains("FL-08");
        assertThat(value.getColors()).contains("do");
        assertThat(value.getColorCounts()).contains(12);
        assertThat(value.getPieceCounts()).contains(10);
        assertThat(value.getProductFamilies()).contains(MaterialAttributes.ProductFamily.GEL);
        assertThat(value.getFeatures()).contains("bam", "xoa duoc");
    }

    @Test
    void treatsMixedAndMultipleColorAsWildcard() {
        assertThat(extractor.extract("B\u00fat ch\u00ec m\u00e0u l\u1eabn").isColorWildcard()).isTrue();
        assertThat(extractor.extract("B\u00fat s\u00e1p nhi\u1ec1u m\u00e0u").isColorWildcard()).isTrue();
    }

    @Test
    void extractsNumericModelCodesFromLeadingAndLabeledForms() {
        assertThat(extractor.extract("37013_But chi 135mm").getModelCodes()).contains("37013");
        assertThat(extractor.extract("But chi 135mm ma 37013").getModelCodes()).contains("37013");
        assertThat(extractor.extract("FL-08 but gel").getModelCodes()).contains("FL-08");
    }

    @Test
    void distinguishesSpecificBlueAndGreen() {
        assertThat(extractor.extract("But mau xanh duong").getColors()).containsExactly("xanh_duong");
        assertThat(extractor.extract("But mau xanh la").getColors()).containsExactly("xanh_la");
    }

    @Test
    void extractsBenchmarkDrivenFamiliesAndCompactPieceCounts() {
        assertThat(extractor.extract("3043 Tay den").getProductFamilies()).contains(MaterialAttributes.ProductFamily.ERASER);
        assertThat(extractor.extract("6220 Thuoc thang 20cm").getProductFamilies()).contains(MaterialAttributes.ProductFamily.RULER);
        assertThat(extractor.extract("Vi 5C mo hinh").getPieceCounts()).contains(5);
    }

    @Test
    void distinguishesPencilFromPencilSharpener() {
        assertThat(extractor.extract("But chi go Deli C085").getProductFamilies())
            .containsExactly(MaterialAttributes.ProductFamily.PENCIL);
        assertThat(extractor.extract("Got but chi Deli katuri").getProductFamilies())
            .containsExactly(MaterialAttributes.ProductFamily.SHARPENER);
    }

    @Test
    void missingTextProducesNoAttributes() {
        assertThat(extractor.extract(null).isEmpty()).isTrue();
        assertThat(extractor.extract("   ").isEmpty()).isTrue();
    }
}
