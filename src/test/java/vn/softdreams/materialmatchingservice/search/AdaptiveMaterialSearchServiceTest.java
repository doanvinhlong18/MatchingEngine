package vn.softdreams.materialmatchingservice.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import vn.softdreams.materialmatchingservice.query.AttributeExtractor;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;
import vn.softdreams.materialmatchingservice.query.QueryNormalizer;

class AdaptiveMaterialSearchServiceTest {
    private final UUID company = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private final QueryNormalizer normalizer = new QueryNormalizer();
    private final MaterialSearchProperties properties = new MaterialSearchProperties();
    private HybridMaterialSearchService baseline;
    private ElasticsearchMaterialStore store;
    private JointMatcherClient joint;
    private AdaptiveMaterialSearchService service;

    @BeforeEach
    void setup() throws Exception {
        baseline = mock(HybridMaterialSearchService.class); store = mock(ElasticsearchMaterialStore.class);
        joint = mock(JointMatcherClient.class);
        StaticListableBeanFactory beans = new StaticListableBeanFactory(); beans.addBean("joint", joint);
        properties.getAttributes().setEnabled(true);
        service = new AdaptiveMaterialSearchService(baseline, store, new MaterialAttributeValidator(new AttributeExtractor(), properties),
            new ConfidenceGate(properties, new ObjectMapper()), beans.getBeanProvider(JointMatcherClient.class),
            properties, new SimpleMeterRegistry(), new ObjectMapper());
        when(store.uniqueExactCandidates(anyString(), anyString(), anyList())).thenAnswer(call -> {
            List<String> ids = new ArrayList<>();
            for (MaterialSearchDocument document : (List<MaterialSearchDocument>) call.getArgument(2)) { ids.add(document.getMaterialGoodsId()); }
            return ids;
        });
    }

    @Test
    void entropyGateOnlySendsDiffuseOutputToFineTunedModel(@TempDir java.nio.file.Path directory) throws Exception {
        java.nio.file.Path policy = directory.resolve("entropy.json");
        ObjectMapper mapper = new ObjectMapper();
        mapper.writeValue(policy.toFile(), Map.of("schema_version", 2, "calibrated", true,
            "method", "top5-score-entropy.v1", "score_source", ConfidenceGate.SCORE_SOURCE,
            "policy_version", "routing-test.v2", "embedding_model_id", properties.getEmbedding().getModelId(),
            "temperature", 0.1, "max_normalized_entropy", 0.5));
        properties.getAdaptive().setGatePolicyFile(policy.toString());
        StaticListableBeanFactory beans = new StaticListableBeanFactory(); beans.addBean("joint", joint);
        service = new AdaptiveMaterialSearchService(baseline, store, new MaterialAttributeValidator(new AttributeExtractor(), properties),
            new ConfidenceGate(properties, mapper), beans.getBeanProvider(JointMatcherClient.class),
            properties, new SimpleMeterRegistry(), mapper);
        when(baseline.searchBaseline(any(), anyString(), anyList())).thenReturn(List.of(
            scoredPool("Viet xanh", 0.99, 0.1, 0.08, 0.06, 0.02),
            scoredPool("Viet do", 0.99, 0.98, 0.97, 0.96, 0.95)));
        when(joint.match(anyList())).thenReturn(List.of(outcome(2)));
        List<AdaptiveQueryResult> results = service.search(company, "test", List.of(query("Dung cu xanh"), query("Dung cu do")));
        assertThat(results.get(0).getDecision()).isEqualTo(AdaptiveQueryResult.Decision.BASELINE_SELECTED);
        assertThat(results.get(0).getReason()).isEqualTo("concentrated_distribution");
        assertThat(results.get(1).getDecision()).isEqualTo(AdaptiveQueryResult.Decision.MODEL_SELECTED);
        ArgumentCaptor<List<JointMatchRequest>> requests = ArgumentCaptor.forClass(List.class);
        verify(joint).match(requests.capture());
        assertThat(requests.getValue()).hasSize(1);
        assertThat(requests.getValue().get(0).getQueryId()).isEqualTo("q1");
        assertThat(requests.getValue().get(0).getCandidates()).hasSize(5);
        verify(baseline, times(1)).searchBaseline(any(), anyString(), anyList());
    }

    @Test
    void mixedBatchOnlySendsHardSubsetToJointAndPreservesNone() {
        QueryFeatures easy = query("But bi xanh"), hard = query("Do dung viet");
        when(baseline.searchBaseline(eq(company), eq("test"), anyList())).thenReturn(List.of(pool("But bi xanh"), pool("Viet xanh")));
        when(joint.match(anyList())).thenReturn(List.of(outcome(5)));
        List<AdaptiveQueryResult> result = service.search(company, "test", List.of(easy, hard));
        assertThat(result.get(0).getDecision()).isEqualTo(AdaptiveQueryResult.Decision.BASELINE_SELECTED);
        assertThat(result.get(1).getDecision()).isEqualTo(AdaptiveQueryResult.Decision.MODEL_NONE);
        assertThat(result.get(1).needsLegacyFallback()).isFalse();
        ArgumentCaptor<List<JointMatchRequest>> requests = ArgumentCaptor.forClass(List.class);
        verify(joint).match(requests.capture());
        assertThat(requests.getValue()).hasSize(1);
        assertThat(requests.getValue().get(0).getQueryId()).isEqualTo("q1");
        assertThat(requests.getValue().get(0).getQuery()).isEqualTo("Do dung viet");
        verify(baseline, times(1)).searchBaseline(any(), anyString(), anyList());
        verify(baseline, never()).search(any(), anyString(), anyList());
    }

    @Test
    void exactWithoutGlobalUniquenessMustUseJoint() {
        when(store.uniqueExactCandidates(anyString(), anyString(), anyList())).thenReturn(Collections.singletonList(null));
        when(baseline.searchBaseline(any(), anyString(), anyList())).thenReturn(List.of(pool("But bi xanh")));
        when(joint.match(anyList())).thenReturn(List.of(outcome(2)));
        AdaptiveQueryResult result = service.search(company, "test", List.of(query("But bi xanh"))).get(0);
        assertThat(result.getDecision()).isEqualTo(AdaptiveQueryResult.Decision.MODEL_SELECTED);
        assertThat(result.getCandidates().get(0).getDocument().getMaterialGoodsCode()).isEqualTo("MG-2");
    }

    @Test
    void modelSelectionCannotOverrideHardAttributeConflict() {
        HybridBaselineResult pool = pool("Nuoc 355ml");
        QueryFeatures query = new QueryFeatures("Nuoc 500ml", "Nuoc 500ml", "NUOC 500ML", "Nuoc 500ml", List.of("nuoc", "500ml"),
            new AttributeExtractor().extract("Nuoc 500ml"));
        when(baseline.searchBaseline(any(), anyString(), anyList())).thenReturn(List.of(pool));
        when(joint.match(anyList())).thenAnswer(call -> {
            List<JointMatchRequest> requests = call.getArgument(0);
            int conflicting = -1;
            for (int i = 0; i < 5; i++) {
                if (requests.get(0).getCandidates().get(i).getMaterialGoodsName().contains("355ml")) { conflicting = i; }
            }
            return List.of(outcome(conflicting));
        });
        AdaptiveQueryResult result = service.search(company, "test", List.of(query)).get(0);
        assertThat(result.getDecision()).isEqualTo(AdaptiveQueryResult.Decision.MODEL_REVIEW);
        assertThat(result.getReason()).isEqualTo("selected_attribute_conflict");
    }

    @Test
    void oneFailedGroupKeepsOtherModelDecision() {
        when(baseline.searchBaseline(any(), anyString(), anyList())).thenReturn(List.of(pool("one"), pool("two")));
        when(joint.match(anyList())).thenReturn(List.of(JointMatchOutcome.failure("timeout"), outcome(3)));
        List<AdaptiveQueryResult> results = service.search(company, "test", List.of(query("a"), query("b")));
        assertThat(results.get(0).getDecision()).isEqualTo(AdaptiveQueryResult.Decision.MODEL_UNAVAILABLE);
        assertThat(results.get(1).getDecision()).isEqualTo(AdaptiveQueryResult.Decision.MODEL_SELECTED);
        assertThat(results.get(1).getCandidates().get(0).getDocument().getMaterialGoodsCode()).isEqualTo("MG-3");
    }

    @Test
    void shortCatalogDoesNotPadOrCallJointAndBlankQueryDoesNotReachBaseline() {
        HybridBaselineResult full = pool("one");
        when(baseline.searchBaseline(any(), anyString(), anyList())).thenReturn(List.of(
            new HybridBaselineResult("test", full.getCandidates().subList(0, 3), full.getBranches())));
        List<AdaptiveQueryResult> results = service.search(company, "test", List.of(query(""), query("a")));
        assertThat(results.get(0).getDecision()).isEqualTo(AdaptiveQueryResult.Decision.EMPTY_QUERY);
        assertThat(results.get(1).getDecision()).isEqualTo(AdaptiveQueryResult.Decision.INSUFFICIENT_CANDIDATES);
        verifyNoInteractions(joint);
    }

    @Test
    void configuredConfidencePolicyCanAbstainOnCandidateWinner() {
        properties.getAdaptive().setMinimumSelectProbability(0.99);
        when(baseline.searchBaseline(any(), anyString(), anyList())).thenReturn(List.of(pool("one")));
        when(joint.match(anyList())).thenReturn(List.of(outcome(0)));
        assertThat(service.search(company, "test", List.of(query("a"))).get(0).getDecision())
            .isEqualTo(AdaptiveQueryResult.Decision.MODEL_REVIEW);
    }

    @Test
    void unicodeEquivalentCandidatesCannotBecomeAConfidentSkuChoice() {
        HybridBaselineResult pool = pool("Bút bi");
        pool.getCandidates().get(1).getDocument().setMaterialGoodsName(
            java.text.Normalizer.normalize("Bút bi", java.text.Normalizer.Form.NFD));
        when(baseline.searchBaseline(any(), anyString(), anyList())).thenReturn(List.of(pool));
        when(joint.match(anyList())).thenReturn(List.of(outcome(0)));
        AdaptiveQueryResult result = service.search(company, "test", List.of(query("Do dung viet"))).get(0);
        assertThat(result.getDecision()).isEqualTo(AdaptiveQueryResult.Decision.MODEL_REVIEW);
        assertThat(result.getReason()).isEqualTo("identical_candidates");
    }

    private QueryFeatures query(String value) {
        return new QueryFeatures(value, value, normalizer.toLexicalKey(value), value,
            normalizer.tokenize(normalizer.toUnaccentedLower(value)), Map.of());
    }

    private HybridBaselineResult pool(String firstName) {
        List<HybridMaterialCandidate> candidates = new ArrayList<>(); List<MaterialSearchHit> hits = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            MaterialSearchDocument document = new MaterialSearchDocument();
            document.setMaterialGoodsId(new UUID(0, 100 + i).toString()); document.setMaterialGoodsCode("MG-" + i);
            document.setMaterialGoodsName(i == 0 ? firstName : "fabricated alternative " + i);
            candidates.add(new HybridMaterialCandidate(document, 0.99 - i * 0.01, i == 0, 0.8, 0.9, 0, 5d - i, 0.9 - i * 0.01));
            hits.add(new MaterialSearchHit(document, i + 1, 0.9 - i * 0.01));
        }
        return new HybridBaselineResult("test", candidates, new HybridSearchBranches(hits, hits, true));
    }

    private HybridBaselineResult scoredPool(String firstName, double... scores) {
        HybridBaselineResult original = pool(firstName);
        List<HybridMaterialCandidate> candidates = new ArrayList<>();
        for (int i = 0; i < scores.length; i++) {
            candidates.add(new HybridMaterialCandidate(original.getCandidates().get(i).getDocument(), scores[i], false, 0.8));
        }
        return new HybridBaselineResult("test", candidates, original.getBranches());
    }

    private JointMatchOutcome outcome(int winner) {
        List<Double> logits = new ArrayList<>(), probabilities = new ArrayList<>();
        for (int i = 0; i < 6; i++) { logits.add(i == winner ? 4d : 0d); probabilities.add(i == winner ? 0.9d : 0.02d); }
        return JointMatchOutcome.success(logits, probabilities, winner);
    }
}
