package vn.softdreams.materialmatchingservice.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import vn.softdreams.materialmatchingservice.domain.Candidate;
import vn.softdreams.materialmatchingservice.domain.MaterialAlias;
import vn.softdreams.materialmatchingservice.domain.MaterialGoodsCandidateRow;
import vn.softdreams.materialmatchingservice.query.AliasExpander;
import vn.softdreams.materialmatchingservice.query.AttributeExtractor;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;
import vn.softdreams.materialmatchingservice.query.QueryNormalizer;
import vn.softdreams.materialmatchingservice.query.QueryProcessor;
import vn.softdreams.materialmatchingservice.query.UnitNormalizer;
import vn.softdreams.materialmatchingservice.repository.MaterialAliasRepository;

/**
 * End-to-end (thuan Java, khong Spring context) qua QueryProcessor + CandidateUnionService - phu
 * kin muc 4 Case 6 (viet tat/alias): "XM HT PCB40 50KG" phai match duoc "Xi mang Ha Tien PCB 40 -
 * Bao 50kg" sau khi AliasExpander mo rong XM/HT.
 */
@ExtendWith(MockitoExtension.class)
class CandidateUnionServiceTest {

    @Mock
    private MaterialAliasRepository materialAliasRepository;

    @Test
    void union_case6_abbreviationExpandsAndMatches() {
        UUID companyId = UUID.randomUUID();
        when(materialAliasRepository.findApplicableAliases(companyId))
            .thenReturn(List.of(alias("XM", "xi mang"), alias("HT", "ha tien")));

        QueryProcessor queryProcessor = newQueryProcessor();
        CandidateUnionService unionService = newCandidateUnionService();

        QueryFeatures features = queryProcessor.process("XM HT PCB40 50KG", companyId);

        UUID materialGoodsId = UUID.randomUUID();
        MaterialGoodsCandidateRow candidate = new MaterialGoodsCandidateRow(materialGoodsId, "VT005", "Xi măng Hà Tiên PCB 40 - Bao 50kg");

        List<Candidate> results = unionService.union(features, List.of(candidate));

        assertThat(results).isNotEmpty();
        assertThat(results.get(0).getMaterialGoodsId()).isEqualTo(materialGoodsId);
        assertThat(results.get(0).getScore()).isGreaterThanOrEqualTo(0.5);
    }

    @Test
    void union_noStrongMatch_stillReturnsTopKSortedByScore() {
        UUID companyId = UUID.randomUUID();
        when(materialAliasRepository.findApplicableAliases(companyId)).thenReturn(List.of());

        QueryFeatures features = newQueryProcessor().process("but long kim fl 08 tim", companyId);
        List<MaterialGoodsCandidateRow> pool = List.of(
            new MaterialGoodsCandidateRow(UUID.randomUUID(), "VT006", "album"),
            new MaterialGoodsCandidateRow(UUID.randomUUID(), "VT005", "but long kim fl 04 tim"),
            new MaterialGoodsCandidateRow(UUID.randomUUID(), "VT004", "but bi xanh"),
            new MaterialGoodsCandidateRow(UUID.randomUUID(), "VT003", "giay a4"),
            new MaterialGoodsCandidateRow(UUID.randomUUID(), "VT002", "but long bang xanh"),
            new MaterialGoodsCandidateRow(UUID.randomUUID(), "VT001", "kep giay")
        );

        List<Candidate> results = newCandidateUnionService().union(features, pool);

        assertThat(results).hasSize(5);
        assertThat(results.get(0).getMaterialGoodsCode()).isEqualTo("VT005");
        assertThat(results).isSortedAccordingTo(
            java.util.Comparator.comparingDouble(Candidate::getScore).reversed()
        );
    }

    @Test
    void union_scoresMaterialGoodsCodeWhenNameIsDifferent() {
        UUID companyId = UUID.randomUUID();
        when(materialAliasRepository.findApplicableAliases(companyId)).thenReturn(List.of());

        QueryFeatures features = newQueryProcessor().process("but long kim fl 08 tim", companyId);
        UUID expectedId = UUID.randomUUID();
        List<MaterialGoodsCandidateRow> pool = List.of(
            new MaterialGoodsCandidateRow(expectedId, "but long kim fl 08 tim", "san pham van phong"),
            new MaterialGoodsCandidateRow(UUID.randomUUID(), "VT002", "but bi xanh")
        );

        List<Candidate> results = newCandidateUnionService().union(features, pool);

        assertThat(results.get(0).getMaterialGoodsId()).isEqualTo(expectedId);
        assertThat(results.get(0).getScore()).isEqualTo(1.0);
    }

    private MaterialAlias alias(String aliasText, String canonicalValue) {
        MaterialAlias materialAlias = new MaterialAlias();
        materialAlias.setId(UUID.randomUUID());
        materialAlias.setAlias(aliasText);
        materialAlias.setCanonicalValue(canonicalValue);
        materialAlias.setSource("SYSTEM");
        materialAlias.setCreatedDate(LocalDateTime.now());
        return materialAlias;
    }

    private QueryProcessor newQueryProcessor() {
        QueryProcessor processor = new QueryProcessor();
        ReflectionTestUtils.setField(processor, "queryNormalizer", new QueryNormalizer());
        AliasExpander aliasExpander = new AliasExpander();
        ReflectionTestUtils.setField(aliasExpander, "materialAliasRepository", materialAliasRepository);
        ReflectionTestUtils.setField(processor, "aliasExpander", aliasExpander);
        ReflectionTestUtils.setField(processor, "unitNormalizer", new UnitNormalizer());
        ReflectionTestUtils.setField(processor, "attributeExtractor", new AttributeExtractor());
        return processor;
    }

    private CandidateUnionService newCandidateUnionService() {
        CandidateUnionService unionService = new CandidateUnionService();
        QueryNormalizer normalizer = new QueryNormalizer();

        ExactRetriever exactRetriever = new ExactRetriever();
        ReflectionTestUtils.setField(exactRetriever, "queryNormalizer", normalizer);

        TokenSetRetriever tokenSetRetriever = new TokenSetRetriever();
        ReflectionTestUtils.setField(tokenSetRetriever, "queryNormalizer", normalizer);

        FuzzyRetriever fuzzyRetriever = new FuzzyRetriever();
        ReflectionTestUtils.setField(fuzzyRetriever, "queryNormalizer", normalizer);

        ReflectionTestUtils.setField(unionService, "exactRetriever", exactRetriever);
        ReflectionTestUtils.setField(unionService, "tokenSetRetriever", tokenSetRetriever);
        ReflectionTestUtils.setField(unionService, "fuzzyRetriever", fuzzyRetriever);
        return unionService;
    }
}
