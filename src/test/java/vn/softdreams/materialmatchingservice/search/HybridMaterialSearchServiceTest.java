package vn.softdreams.materialmatchingservice.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.util.ReflectionTestUtils;
import vn.softdreams.materialmatchingservice.cdc.CdcNormalizerProperties;
import vn.softdreams.materialmatchingservice.query.AttributeExtractor;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;
import vn.softdreams.materialmatchingservice.query.QueryNormalizer;
import vn.softdreams.materialmatchingservice.retrieval.CandidateUnionService;
import vn.softdreams.materialmatchingservice.retrieval.ExactRetriever;
import vn.softdreams.materialmatchingservice.retrieval.FuzzyRetriever;
import vn.softdreams.materialmatchingservice.retrieval.TokenSetRetriever;

class HybridMaterialSearchServiceTest {
    private static final UUID COMPANY_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private final QueryNormalizer normalizer = new QueryNormalizer();
    private final AttributeExtractor extractor = new AttributeExtractor();

    @Test
    void adaptiveBaselineEmbedsEveryQueryAndNeverCallsGte() {
        MaterialSearchProperties properties = properties(true, true);
        HybridSearchBranches branches = branches(document("But bi xanh", "MG-1"), document("Giay A4", "MG-2"));
        ElasticsearchMaterialStore store = store(branches);
        when(store.search(eq("test"), eq(COMPANY_ID.toString()), anyList())).thenReturn(List.of(branches, branches));
        EmbeddingProvider embeddings = mock(EmbeddingProvider.class);
        when(embeddings.embedQueries(anyList())).thenReturn(List.of(new float[384], new float[384]));
        RerankerClient gte = mock(RerankerClient.class);
        QueryFeatures easy = new QueryFeatures("But bi xanh", "but bi xanh", "BUT BI XANH", List.of("but", "bi", "xanh"), Collections.emptyMap());
        QueryFeatures hard = new QueryFeatures("Do dung viet", "do dung viet", "DO DUNG VIET", List.of("do", "dung", "viet"), Collections.emptyMap());
        List<HybridBaselineResult> results = service(properties, store, embeddings, gte).searchBaseline(COMPANY_ID, "test", List.of(easy, hard));
        assertThat(results).hasSize(2);
        org.mockito.Mockito.verify(embeddings).embedQueries(List.of("but bi xanh", "do dung viet"));
        verifyNoInteractions(gte);
    }

    @Test
    void hardConflictIsDemotedBelowCompatibleCandidatesEvenWhenRerankerPrefersIt() {
        MaterialSearchProperties properties = properties(true, true);
        ElasticsearchMaterialStore store = store(branches(
            document("But gel FL-08 mau do 0,5 mm", "MG-1"),
            document("But bi FL-09 mau xanh 0,7 mm", "MG-2"),
            document("But gel FL-08 mau do", "MG-3")));
        AtomicReference<RerankRequest> captured = new AtomicReference<>();
        RerankerClient reranker = requests -> {
            captured.set(requests.get(0));
            List<Double> scores = new java.util.ArrayList<>();
            for (String text : requests.get(0).getTexts()) {
                scores.add(text.contains("FL-09") ? 0.7d : text.contains("0,5") ? 0.6d : 0.9d);
            }
            return Collections.singletonList(RerankOutcome.success(scores));
        };

        List<HybridMaterialCandidate> result = service(properties, store, reranker)
            .search(COMPANY_ID, "test", Collections.singletonList(query("FL-08 but gel mau do 0,5 mm"))).get(0);

        assertThat(captured.get().getTexts()).hasSize(3);
        assertThat(result).extracting(value -> value.getDocument().getMaterialGoodsCode())
            .containsExactly("MG-3", "MG-1", "MG-2");
        assertThat(result.get(2).getAttributePenalty()).isGreaterThanOrEqualTo(0.3d);
    }

    @Test
    void negativeHardPenaltyKeepsLegacyRemovalBehaviour() {
        MaterialSearchProperties properties = properties(true, false);
        properties.getAttributes().setHardPenalty(-1d);
        ElasticsearchMaterialStore store = store(branches(
            document("But bi FL-09 mau xanh 0,7 mm", "MG-2"),
            document("But gel FL-08 mau do", "MG-3")));

        List<HybridMaterialCandidate> result = service(properties, store, null)
            .search(COMPANY_ID, "test", Collections.singletonList(query("FL-08 but gel mau do"))).get(0);

        assertThat(result).extracting(value -> value.getDocument().getMaterialGoodsCode()).containsExactly("MG-3");
    }

    @Test
    void sameTypeCandidateWithDifferentSizeStaysInSuggestionList() {
        // Live case: "Nuoc khoang ... 500ml" vs catalog "Nuoc khoang Faith ... 355ml" (lexical #1, semantic #1)
        // used to be hard-rejected, leaving only other product types in the list.
        MaterialSearchProperties properties = properties(true, false);
        ElasticsearchMaterialStore store = store(branches(
            document("Nuoc khoang Faith chanh muoi co gas 4bl x 6chai x 355ml", "MG-FAITH"),
            document("Hong tra TEA365 huong dao 4bl x 6chai x 500ml", "MG-TEA")));

        List<HybridMaterialCandidate> result = service(properties, store, null)
            .search(COMPANY_ID, "test", Collections.singletonList(query("Nuoc khoang Lemona co gas 4bl x 6chai x 500ml"))).get(0);

        assertThat(result).extracting(value -> value.getDocument().getMaterialGoodsCode()).contains("MG-FAITH", "MG-TEA");
    }

    @Test
    void attributeValidationLooksBeyondTheFirstFiveRankedCandidates() {
        MaterialSearchProperties properties = properties(true, false);
        MaterialSearchDocument[] documents = new MaterialSearchDocument[7];
        for (int i = 0; i < 6; i++) { documents[i] = document("But bi FL-0" + (i + 1) + "9 mau xanh", "MG-WRONG-" + i); }
        documents[6] = document("But gel FL-08 mau do", "MG-RIGHT");
        ElasticsearchMaterialStore store = store(branches(documents));

        List<HybridMaterialCandidate> result = service(properties, store, null)
            .search(COMPANY_ID, "test", Collections.singletonList(query("FL-08 but gel mau do"))).get(0);

        assertThat(result.get(0).getDocument().getMaterialGoodsCode()).isEqualTo("MG-RIGHT");
        assertThat(result).hasSize(5);
    }

    @Test
    void exactMatchUsesFreshKeyWhenIndexedNormalizedNameIsStale() {
        // Index built by the old normalizer dropped "đ": "Đã giảm 72 đồng" -> "A GIAM 72 ONG"
        MaterialSearchProperties properties = properties(false, false);
        MaterialSearchDocument exact = document("Đã giảm 72 đồng", "MG-EXACT");
        exact.setNormalizedName("A GIAM 72 ONG");
        ElasticsearchMaterialStore store = store(branches(document("Đã giảm 240 đồng", "MG-OTHER"), exact));

        List<HybridMaterialCandidate> result = service(properties, store, null)
            .search(COMPANY_ID, "test", Collections.singletonList(query("Đã giảm 72 đồng"))).get(0);

        assertThat(result.get(0).isExact()).isTrue();
        assertThat(result.get(0).getDocument().getMaterialGoodsCode()).isEqualTo("MG-EXACT");
    }

    @Test
    void embedsSemanticTextInsteadOfUnaccentedRetrievalText() {
        MaterialSearchProperties properties = properties(false, false);
        ElasticsearchMaterialStore store = store(branches(document("But chi go", "MG-1")));
        AtomicReference<List<String>> captured = new AtomicReference<>();
        EmbeddingProvider embedding = mock(EmbeddingProvider.class);
        when(embedding.embedQueries(anyList())).thenAnswer(invocation -> {
            captured.set(invocation.getArgument(0));
            return Collections.singletonList(new float[] { 1f });
        });
        QueryFeatures query = new QueryFeatures("B\u00fat ch\u00ec g\u1ed7", "B\u00fat ch\u00ec g\u1ed7", "BUT CHI GO",
            "but chi go", Arrays.asList("but", "chi", "go"), extractor.extract("B\u00fat ch\u00ec g\u1ed7"));

        service(properties, store, embedding, null)
            .search(COMPANY_ID, "test", Collections.singletonList(query));

        assertThat(captured.get()).containsExactly("B\u00fat ch\u00ec g\u1ed7");
    }

    @Test
    void softPenaltyCanReorderCandidatesWithoutRemovingThem() {
        MaterialSearchProperties properties = properties(true, false);
        MaterialSearchDocument mismatch = document("But kim 12 cai", "MG-1");
        MaterialSearchDocument compatible = document("But bam 10 cai", "MG-2");
        ElasticsearchMaterialStore store = store(branches(mismatch, compatible));

        List<HybridMaterialCandidate> result = service(properties, store, null)
            .search(COMPANY_ID, "test", Collections.singletonList(query("But bam 10 cai"))).get(0);

        assertThat(result).extracting(value -> value.getDocument().getMaterialGoodsCode())
            .containsExactly("MG-2", "MG-1");
        assertThat(result.get(1).getAttributePenalty()).isGreaterThan(0d);
    }

    @Test
    void fallsBackToBaseRankingWhenEveryCandidateIsHardRejected() {
        MaterialSearchProperties properties = properties(true, false);
        ElasticsearchMaterialStore store = store(branches(
            document("But bi FL-09 mau xanh", "MG-1"),
            document("But chi FL-10 mau den", "MG-2")));

        List<HybridMaterialCandidate> result = service(properties, store, null)
            .search(COMPANY_ID, "test", Collections.singletonList(query("FL-08 gel but mau do"))).get(0);

        assertThat(result).hasSize(2);
        assertThat(result).extracting(value -> value.getDocument().getMaterialGoodsCode())
            .containsExactly("MG-1", "MG-2");
    }

    @Test
    void exactEvidenceSkipsRerankerAndRemainsFirst() {
        MaterialSearchProperties properties = properties(true, true);
        String raw = "But gel FL-08 mau do";
        MaterialSearchDocument exact = document("Noi dung khac", "MG-EXACT");
        exact.setNormalizedName(normalizer.toLexicalKey(raw));
        ElasticsearchMaterialStore store = store(branches(exact, document("But gel FL-08", "MG-2")));
        RerankerClient reranker = mock(RerankerClient.class);

        List<HybridMaterialCandidate> result = service(properties, store, reranker)
            .search(COMPANY_ID, "test", Collections.singletonList(query(raw))).get(0);

        assertThat(result.get(0).isExact()).isTrue();
        assertThat(result.get(0).getDocument().getMaterialGoodsCode()).isEqualTo("MG-EXACT");
        verifyNoInteractions(reranker);
    }

    @Test
    void rerankerFailurePreservesBaseOrderAndTopFiveContract() {
        MaterialSearchProperties properties = properties(false, true);
        properties.getReranker().setShortlistSize(10);
        MaterialSearchDocument[] documents = new MaterialSearchDocument[7];
        for (int i = 0; i < documents.length; i++) { documents[i] = document("Vat tu " + i, "MG-" + i); }
        ElasticsearchMaterialStore store = store(branches(documents));
        RerankerClient reranker = requests -> Collections.singletonList(RerankOutcome.failure("timeout"));

        List<HybridMaterialCandidate> result = service(properties, store, reranker)
            .search(COMPANY_ID, "test", Collections.singletonList(query("Vat tu"))).get(0);

        assertThat(result).hasSize(5);
        assertThat(result).extracting(value -> value.getDocument().getMaterialGoodsCode())
            .containsExactly("MG-0", "MG-1", "MG-2", "MG-3", "MG-4");
    }

    @Test
    void disabledPhase3FeaturesPreserveBaselineRanking() {
        MaterialSearchProperties properties = properties(false, false);
        ElasticsearchMaterialStore store = store(branches(
            document("But bi FL-09 mau xanh", "MG-1"),
            document("But gel FL-08 mau do", "MG-2")));

        List<HybridMaterialCandidate> result = service(properties, store, null)
            .search(COMPANY_ID, "test", Collections.singletonList(query("But gel FL-08 mau do"))).get(0);

        assertThat(result).extracting(value -> value.getDocument().getMaterialGoodsCode())
            .containsExactly("MG-2", "MG-1");
        assertThat(result).allMatch(value -> value.getAttributePenalty() == 0d && !value.isReranked());
    }

    @Test
    void skipsRerankerWhenTopCandidatesAreNotAmbiguous() {
        MaterialSearchProperties properties = properties(false, true);
        properties.getReranker().setAmbiguityMargin(0.001d);
        ElasticsearchMaterialStore store = store(branches(
            document("Vat tu mot", "MG-1"), document("Vat tu hai", "MG-2")));
        RerankerClient reranker = mock(RerankerClient.class);

        service(properties, store, reranker)
            .search(COMPANY_ID, "test", Collections.singletonList(query("Vat tu")));

        verifyNoInteractions(reranker);
    }

    private HybridMaterialSearchService service(MaterialSearchProperties properties, ElasticsearchMaterialStore store,
        RerankerClient reranker) {
        return service(properties, store, null, reranker);
    }

    private HybridMaterialSearchService service(MaterialSearchProperties properties, ElasticsearchMaterialStore store,
        EmbeddingProvider embedding, RerankerClient reranker) {
        StaticListableBeanFactory factory = new StaticListableBeanFactory();
        if (embedding != null) { factory.addBean("embedding", embedding); }
        if (reranker != null) { factory.addBean("reranker", reranker); }
        return new HybridMaterialSearchService(properties, registry(), store,
            factory.getBeanProvider(EmbeddingProvider.class), factory.getBeanProvider(RerankerClient.class),
            candidateUnion(), new MaterialAttributeValidator(extractor, properties), new SimpleMeterRegistry());
    }

    private ElasticsearchMaterialStore store(HybridSearchBranches value) {
        ElasticsearchMaterialStore store = mock(ElasticsearchMaterialStore.class);
        when(store.isReadAliasReady()).thenReturn(true);
        when(store.search(eq("test"), eq(COMPANY_ID.toString()), anyList()))
            .thenReturn(Collections.singletonList(value));
        return store;
    }

    private HybridSearchBranches branches(MaterialSearchDocument... documents) {
        java.util.ArrayList<MaterialSearchHit> hits = new java.util.ArrayList<>();
        for (int i = 0; i < documents.length; i++) { hits.add(new MaterialSearchHit(documents[i], i + 1, 1d - i * 0.01d)); }
        return new HybridSearchBranches(hits, Collections.emptyList());
    }

    private MaterialSearchDocument document(String name, String code) {
        MaterialSearchDocument value = new MaterialSearchDocument();
        value.setMaterialGoodsId(UUID.nameUUIDFromBytes(code.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString());
        value.setMaterialGoodsCode(code); value.setMaterialGoodsName(name);
        value.setNormalizedCode(normalizer.toLexicalKey(code)); value.setNormalizedName(normalizer.toLexicalKey(name));
        value.setUnits(Collections.emptyList()); return value;
    }

    private QueryFeatures query(String raw) {
        String lexical = normalizer.toLexicalKey(raw);
        return new QueryFeatures(raw, raw, lexical, raw, normalizer.tokenize(raw), extractor.extract(raw));
    }

    private MaterialSearchProperties properties(boolean attributes, boolean reranker) {
        MaterialSearchProperties value = new MaterialSearchProperties(); value.setEnabled(true);
        value.getAttributes().setEnabled(attributes); value.getReranker().setEnabled(reranker);
        value.getReranker().setAmbiguityMargin(1d); return value;
    }

    private CdcSourceRegistry registry() {
        CdcNormalizerProperties properties = new CdcNormalizerProperties();
        CdcNormalizerProperties.Source source = new CdcNormalizerProperties.Source();
        source.setDatabase("TEST"); source.setRoutingKey("test");
        properties.setSources(Collections.singletonMap("test", source));
        return new CdcSourceRegistry(properties);
    }

    private CandidateUnionService candidateUnion() {
        CandidateUnionService union = new CandidateUnionService();
        ExactRetriever exact = new ExactRetriever(); TokenSetRetriever token = new TokenSetRetriever(); FuzzyRetriever fuzzy = new FuzzyRetriever();
        ReflectionTestUtils.setField(exact, "queryNormalizer", normalizer);
        ReflectionTestUtils.setField(token, "queryNormalizer", normalizer);
        ReflectionTestUtils.setField(fuzzy, "queryNormalizer", normalizer);
        ReflectionTestUtils.setField(union, "exactRetriever", exact);
        ReflectionTestUtils.setField(union, "tokenSetRetriever", token);
        ReflectionTestUtils.setField(union, "fuzzyRetriever", fuzzy);
        return union;
    }
}
