package vn.softdreams.materialmatchingservice.search;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.List;
import org.junit.jupiter.api.Test;
import vn.softdreams.materialmatchingservice.query.AttributeExtractor;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;

class ProductIdentityEvidenceTest {
    private QueryFeatures query(String text) {
        return new QueryFeatures(text,text,text,text,List.of(text.split(" ")),new AttributeExtractor().extract(text));
    }
    private MaterialSearchDocument document(String name) {
        MaterialSearchDocument doc=new MaterialSearchDocument();doc.setMaterialGoodsName(name);return doc;
    }
    @Test void preservesFullIdentityWhenWordsAreReorderedOrWarehouseAbbreviationsChange() {
        assertThat(ProductIdentityEvidence.fullNameMatches(query("DEXIPHARM 15 VB C/500 IMEX"),
            document("15 VB C/500 IMEX | DEXIPHARM"))).isTrue();
        assertThat(ProductIdentityEvidence.fullNameMatches(query("Dorithricin 0,5mg (Hộp 2 vỉ x 10 viên) - Đức"),
            document("dorithricin 0,5mg (h. 2 vi x 10 v) - duc"))).isTrue();
    }
    @Test void doesNotEraseDifferentModelsStrengthsOrPackSizes() {
        assertThat(ProductIdentityEvidence.fullNameMatches(query("Bugi NGK CPR6EA-9"),document("Bugi NGK CPR8EA"))).isFalse();
        assertThat(ProductIdentityEvidence.fullNameMatches(query("Thuốc A 5mg"),document("Thuốc A 10mg"))).isFalse();
        assertThat(ProductIdentityEvidence.fullNameMatches(query("Bút TL-025 10 cái"),document("Bút TL-025 20 cái"))).isFalse();
    }
    @Test void unsupportedBaselineDoesNotFillAnotherProductOrAQueriedMissingModel() {
        assertThat(ProductIdentityEvidence.supportsBaselineSelection(query("Ắc quy GS GTZ6V"),document("giấy gói quà"))).isFalse();
        assertThat(ProductIdentityEvidence.supportsBaselineSelection(query("Bugi NGK CPR6EA-9"),document("Bugi NGK CPR8EA"))).isFalse();
        assertThat(ProductIdentityEvidence.supportsBaselineSelection(query("Bugi NGK CPR6EA-9"),document("Bugi NGK CPR6EA-9"))).isTrue();
    }
}
