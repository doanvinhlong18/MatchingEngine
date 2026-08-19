package vn.softdreams.materialmatchingservice.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import vn.softdreams.materialmatchingservice.domain.MaterialAlias;
import vn.softdreams.materialmatchingservice.repository.MaterialAliasRepository;

@ExtendWith(MockitoExtension.class)
class AliasExpanderTest {

    @Mock
    private MaterialAliasRepository materialAliasRepository;

    private AliasExpander aliasExpander;

    @BeforeEach
    void setUp() {
        aliasExpander = new AliasExpander();
        org.springframework.test.util.ReflectionTestUtils.setField(aliasExpander, "materialAliasRepository", materialAliasRepository);
    }

    @Test
    void expand_substitutesSingleWordAndMultiWordAliases_mucVideo8_4Examples() {
        UUID companyId = UUID.randomUUID();
        when(materialAliasRepository.findApplicableAliases(companyId)).thenReturn(seedAliases());

        // Case 6: "XM HT PCB40 50KG" (da qua toUnaccentedLower o QueryProcessor truoc khi toi day)
        String expanded = aliasExpander.expand("xm ht pcb40 50kg", companyId);

        assertThat(expanded).isEqualTo("xi mang ha tien pcb40 50kg");
    }

    @Test
    void expand_prefersLongestPhraseMatch_phi10OverPhiAlone() {
        UUID companyId = UUID.randomUUID();
        when(materialAliasRepository.findApplicableAliases(companyId)).thenReturn(seedAliases());

        String expanded = aliasExpander.expand("thep hoa phat phi 10", companyId);

        assertThat(expanded).isEqualTo("thep hoa phat D10");
    }

    @Test
    void expand_noAliasesFound_returnsTextUnchanged() {
        UUID companyId = UUID.randomUUID();
        when(materialAliasRepository.findApplicableAliases(companyId)).thenReturn(List.of());

        assertThat(aliasExpander.expand("khong co alias nao ca", companyId)).isEqualTo("khong co alias nao ca");
    }

    private List<MaterialAlias> seedAliases() {
        return List.of(
            alias("XM", "xi mang"),
            alias("HT", "ha tien"),
            alias("HP", "hoa phat"),
            alias("PHI 10", "D10"),
            alias("0.5L", "500ml")
        );
    }

    private MaterialAlias alias(String aliasText, String canonicalValue) {
        MaterialAlias materialAlias = new MaterialAlias();
        materialAlias.setId(UUID.randomUUID());
        materialAlias.setCompanyId(null);
        materialAlias.setAlias(aliasText);
        materialAlias.setCanonicalValue(canonicalValue);
        materialAlias.setAliasType("ABBREVIATION");
        materialAlias.setConfidence(1.0);
        materialAlias.setSource("SYSTEM");
        materialAlias.setCreatedDate(LocalDateTime.now());
        return materialAlias;
    }
}
