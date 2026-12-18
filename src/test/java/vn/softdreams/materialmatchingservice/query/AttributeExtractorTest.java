package vn.softdreams.materialmatchingservice.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class AttributeExtractorTest {
    @Test
    void preservesInterleavedModelCodesAndInvoiceCodeBoundaries() {
        assertThat(extractor.extract("Bugi NGK - CPR6EA-9").getModelCodes()).containsExactly("CPR6EA-9");
        assertThat(extractor.extract("Vòng bi NTN: 6201LLU/2AS").getModelCodes()).containsExactly("6201LLU/2AS");
        assertThat(extractor.extract("Ắc quy GS GTZ6V GT6A").getModelCodes()).contains("GTZ6V", "GT6A");
        assertThat(extractor.extract("7C0076BB-Thành phẩm WTZ5S-E(COS)").getModelCodes())
            .contains("7C0076BB", "WTZ5S-E").doesNotContain("7C0076BB-THANH");
        assertThat(extractor.extract("Router AX1500-WIFI").getModelCodes()).containsExactly("AX1500-WIFI");
    }

    @Test
    void dimensionsAndUnitQuantitiesAreNotModelCodes() {
        MaterialAttributes value = extractor.extract("Phớt 21x37x7 450ml 415g 0.5mm 12V");
        assertThat(value.getModelCodes()).isEmpty();
        assertThat(value.getSpecifications().get("dimensions:unspecified:3")).containsExactly("21x37x7");
        assertThat(extractor.extract("Lốp 80/90-14").getSpecifications().get("tyre")).containsExactly("80/90-14");
        assertThat(extractor.extract("Vật tư 2x3cm").getSpecifications().get("dimensions:mm:2")).containsExactly("20x30");
    }

    @Test
    void explicitMotorcycleFamiliesDoNotBecomeStationeryOrSilver() {
        assertThat(extractor.extract("Vòng bi NTN").getProductFamilies()).containsExactly(MaterialAttributes.ProductFamily.BEARING);
        assertThat(extractor.extract("Bạc đạn 6201").getColors()).doesNotContain("bac");
        assertThat(extractor.extract("Vỏ xe 80/90-14").getProductFamilies()).containsExactly(MaterialAttributes.ProductFamily.TYRE);
        assertThat(extractor.extract("Ắc quy GS GT6A").getProductFamilies()).containsExactly(MaterialAttributes.ProductFamily.BATTERY);
    }

    private final AttributeExtractor extractor = new AttributeExtractor();

    @Test
    void doseAndPackageShorthandAreNotManufacturerModels() {
        assertThat(extractor.extract("Dorithricin 0,5mg hộp 2 vỉ x 10 viên").getModelCodes()).isEmpty();
        assertThat(extractor.extract("DEXIPHARM 15 VB C/500 H/100 V/10").getModelCodes()).isEmpty();
        assertThat(extractor.extract("Bugi NGK CPR6EA-9 5mg").getModelCodes()).containsExactly("CPR6EA-9");
    }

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
