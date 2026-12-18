package vn.softdreams.materialmatchingservice.benchmark;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.elasticsearch.client.Request;
import org.elasticsearch.client.RestClient;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.test.util.ReflectionTestUtils;
import vn.softdreams.materialmatchingservice.cdc.CdcNormalizerProperties;
import vn.softdreams.materialmatchingservice.query.*;
import vn.softdreams.materialmatchingservice.repository.MaterialAliasRepository;
import vn.softdreams.materialmatchingservice.retrieval.*;
import vn.softdreams.materialmatchingservice.search.*;

/** Real read-only E5/ES baseline diagnostic. Never calls SQL or mmBERT and never writes ES. */
class BaselineCompanyReplayTest {
    @Test
    void retrieveCompanyQueriesWithIdentityGuards() throws Exception {
        Assumptions.assumeTrue(System.getProperty("baseline.queries") != null, "Company retrieval is opt-in");
        Path output = Path.of(System.getProperty("baseline.output", "target/company-baseline-retrieval.json"));
        if (Files.exists(output)) { throw new IllegalArgumentException("Output already exists"); }
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ch.qos.logback.classic.Level previous = logger.getLevel(); logger.setLevel(ch.qos.logback.classic.Level.WARN);
        try {
            ObjectMapper mapper = new ObjectMapper();
            JsonNode inputs = mapper.readTree(Path.of(System.getProperty("baseline.queries")).toFile());
            MaterialSearchProperties p = new MaterialSearchProperties();
            p.getEmbedding().setEnabled(true); p.getEmbedding().setProvider("local-onnx");
            p.getAttributes().setEnabled(true);
            boolean identityGuards = Boolean.parseBoolean(System.getProperty("baseline.identityGuards", "true"));
            p.getAdaptive().setModelCodeRetrievalEnabled(identityGuards);
            p.getAdaptive().setRequireRetrievalEvidence(identityGuards);
            p.getAdaptive().setRejectUnsafeModelFallback(true);
            p.getAdaptive().setGatePolicyFile(System.getProperty("baseline.gatePolicy", "classpath:config/adaptive/gate-entropy-synthetic-dev.v2.json"));
            YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
            yaml.setResources(new FileSystemResource("src/main/resources/config/application-dev.yml"));
            java.util.Properties config = yaml.getObject();
            String endpoint = config.getProperty("material-matching.search.endpoint");
            java.net.URI uri = java.net.URI.create(endpoint);
            if (!List.of("localhost", "127.0.0.1").contains(uri.getHost())) { throw new IllegalArgumentException("Local Elasticsearch only"); }
            p.setEndpoint(endpoint); p.setUsername(config.getProperty("material-matching.search.username"));
            p.setPassword(config.getProperty("material-matching.search.password"));
            p.setReadAlias(config.getProperty("material-matching.search.read-alias"));
            p.setPhysicalIndex(p.getReadAlias()); // Count the same read alias; never create/switch an index.
            SimpleMeterRegistry metrics = new SimpleMeterRegistry();
            try (RestClient client = new MaterialSearchConfiguration().materialSearchRestClient(p)) {
                LocalOnnxEmbeddingProvider embedding = new LocalOnnxEmbeddingProvider(p, metrics);
                try {
                    ElasticsearchMaterialStore store = new ElasticsearchMaterialStore(client, mapper, p, metrics);
                    ConfidenceGate gate = new ConfidenceGate(p, mapper);
                    CdcNormalizerProperties sources = new CdcNormalizerProperties();
                    CdcNormalizerProperties.Source source = new CdcNormalizerProperties.Source();
                    String sourceId = inputs.get(0).path("sourceId").asText();
                    String companyId = inputs.get(0).path("companyId").asText();
                    source.setRoutingKey("replay"); sources.setSources(Collections.singletonMap(sourceId, source));
                    StaticListableBeanFactory beans = new StaticListableBeanFactory(); beans.addBean("embedding", embedding);
                    beans.addBean("notInference", (JointMatcherClient) requests ->
                        Collections.nCopies(requests.size(), JointMatchOutcome.failure("not_run_in_retrieval_replay")));
                    QueryNormalizer normalizer = new QueryNormalizer();
                    CandidateUnionService union = new CandidateUnionService();
                    ExactRetriever exact = new ExactRetriever(); TokenSetRetriever token = new TokenSetRetriever(); FuzzyRetriever fuzzy = new FuzzyRetriever();
                    ReflectionTestUtils.setField(exact, "queryNormalizer", normalizer); ReflectionTestUtils.setField(token, "queryNormalizer", normalizer);
                    ReflectionTestUtils.setField(fuzzy, "queryNormalizer", normalizer); ReflectionTestUtils.setField(union, "exactRetriever", exact);
                    ReflectionTestUtils.setField(union, "tokenSetRetriever", token); ReflectionTestUtils.setField(union, "fuzzyRetriever", fuzzy);
                    MaterialAttributeValidator validator = new MaterialAttributeValidator(new AttributeExtractor(), p);
                    HybridMaterialSearchService baseline = spy(new HybridMaterialSearchService(p, new CdcSourceRegistry(sources), store,
                        beans.getBeanProvider(EmbeddingProvider.class), beans.getBeanProvider(RerankerClient.class), union, validator, metrics));
                    java.util.concurrent.atomic.AtomicReference<HybridBaselineResult> evidence = new java.util.concurrent.atomic.AtomicReference<>();
                    doAnswer(call -> {
                        List<HybridBaselineResult> values = (List<HybridBaselineResult>) call.callRealMethod();
                        evidence.set(values.get(0)); return values;
                    }).when(baseline).searchBaseline(any(), any(), any());
                    AdaptiveMaterialSearchService adaptive = new AdaptiveMaterialSearchService(baseline, store, validator, gate,
                        beans.getBeanProvider(JointMatcherClient.class), p, metrics, mapper);
                    QueryProcessor processor = new QueryProcessor();
                    MaterialAliasRepository aliases = mock(MaterialAliasRepository.class);
                    when(aliases.findApplicableAliases(any())).thenReturn(Collections.emptyList());
                    AliasExpander expander = new AliasExpander(); ReflectionTestUtils.setField(expander, "materialAliasRepository", aliases);
                    ReflectionTestUtils.setField(processor, "queryNormalizer", normalizer); ReflectionTestUtils.setField(processor, "aliasExpander", expander);
                    ReflectionTestUtils.setField(processor, "unitNormalizer", new UnitNormalizer()); ReflectionTestUtils.setField(processor, "attributeExtractor", new AttributeExtractor());
                    List<Map<String, Object>> rows = new ArrayList<>();
                    for (JsonNode input : inputs) {
                        if (!sourceId.equals(input.path("sourceId").asText()) || !companyId.equals(input.path("companyId").asText())) {
                            throw new IllegalArgumentException("Use queries for one company/source per run");
                        }
                        QueryFeatures query = processor.process(input.path("rawDescription").asText(), UUID.fromString(companyId));
                        AdaptiveQueryResult result = adaptive.search(UUID.fromString(companyId), "replay", List.of(query)).get(0);
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("queryId", input.path("queryId").asText()); row.put("query", query.getOriginalText());
                        row.put("models", query.getAttributes().getModelCodes()); row.put("specifications", query.getAttributes().getSpecifications());
                        row.put("decisionWithoutInference", result.getDecision()); row.put("reason", result.getReason());
                        row.put("features", result.getFeatures()); row.put("baselineMaterialId", result.getBaselineMaterialId());
                        List<HybridMaterialCandidate> finalCandidates = result.getCandidates();
                        String baselineSelected = null;
                        if (!finalCandidates.isEmpty()) {
                            HybridMaterialCandidate first = finalCandidates.get(0);
                            boolean allConflict = finalCandidates.stream().allMatch(c -> validator.validate(query, c.getDocument()).isHardRejected());
                            if (!allConflict && (!identityGuards ||
                                (!validator.validate(query, first.getDocument()).isHardRejected() &&
                                 ProductIdentityEvidence.supportsBaselineSelection(query, first.getDocument())))) {
                                baselineSelected = first.getDocument().getMaterialGoodsId();
                            }
                        }
                        row.put("baselineSelectedMaterialId", baselineSelected);
                        if (Boolean.getBoolean("baseline.fullEvidence")) {
                            row.put("retrieval", evidence.get().getBranches());
                            row.put("rrfBeforeAttributes", evidence.get().getCandidates());
                        }
                        List<Map<String, Object>> top = new ArrayList<>();
                        for (HybridMaterialCandidate c : result.getCandidates()) {
                            Map<String, Object> item = new LinkedHashMap<>(); item.put("id", c.getDocument().getMaterialGoodsId());
                            item.put("name", c.getDocument().getMaterialGoodsName()); item.put("score", c.getScore());
                            item.put("hardConflicts", validator.validate(query, c.getDocument()).getHardConflicts()); top.add(item);
                        }
                        row.put("top5", top); rows.add(row);
                    }
                    JsonNode alias = mapper.readTree(client.performRequest(new Request("GET", "/_alias/" + p.getReadAlias())).getEntity().getContent());
                    Map<String, Object> report = new LinkedHashMap<>(); report.put("mode", "LIVE_ES_LOCAL_ONNX_NO_MMBERT_NO_SQL");
                    report.put("queryCount", rows.size()); report.put("identityGuards", identityGuards);
                    report.put("gatePolicy", gate.getPolicyVersion()); report.put("aliasMapping", alias);
                    report.put("catalogActiveCount", store.countActive(sourceId, companyId));
                    report.put("accuracy", null); report.put("calibrationPerformed", false);
                    report.put("limitations", "No labels or mmBERT calls; per-query diagnostic only, not latency benchmark. DB alias expansion disabled.");
                    report.put("rows", rows); Files.createDirectories(output.toAbsolutePath().getParent());
                    mapper.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), report);
                    System.out.println("LIVE BASELINE queries=" + rows.size() + " -> " + output);
                } finally { embedding.close(); }
            }
        } finally { logger.setLevel(previous); }
    }
}
