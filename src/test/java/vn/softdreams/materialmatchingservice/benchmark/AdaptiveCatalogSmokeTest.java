package vn.softdreams.materialmatchingservice.benchmark;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.http.HttpHost;
import org.elasticsearch.client.RestClient;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.util.ReflectionTestUtils;
import vn.softdreams.materialmatchingservice.cdc.CdcNormalizerProperties;
import vn.softdreams.materialmatchingservice.query.AttributeExtractor;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;
import vn.softdreams.materialmatchingservice.query.QueryProcessor;
import vn.softdreams.materialmatchingservice.search.*;

/** Opt-in read-only inspection of an existing tenant catalog; never writes ES or business DB. */
class AdaptiveCatalogSmokeTest {
    @Test
    void inspectRealCatalogThroughEntropyGateAndPython() throws Exception {
        Assumptions.assumeTrue(Boolean.getBoolean("catalog.smoke.enabled"));
        ((ch.qos.logback.classic.Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME))
            .setLevel(ch.qos.logback.classic.Level.WARN);
        ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        JsonNode input = mapper.readTree(Path.of(System.getProperty("catalog.smoke.input")).toFile());
        UUID company = UUID.fromString(input.path("companyId").asText());
        String sourceId = input.path("sourceId").asText();
        if (sourceId.isEmpty() || !input.path("queries").isArray() || input.path("queries").isEmpty()) {
            throw new IllegalArgumentException("Expected sourceId, companyId and nonempty queries");
        }
        ElasticsearchHybridBenchmarkTest fixture = new ElasticsearchHybridBenchmarkTest();
        MaterialSearchProperties properties = fixture.properties(System.getProperty("catalog.smoke.es", "http://localhost:9200"), "readonly");
        properties.setReadAlias(System.getProperty("catalog.smoke.alias", "material-goods-read-v1"));
        properties.setMode(MaterialSearchProperties.Mode.ADAPTIVE);
        properties.getAttributes().setEnabled(true);
        properties.getReranker().setEnabled(false);
        properties.getJointMatcher().setEnabled(true);
        properties.getJointMatcher().setEndpoint(System.getProperty("catalog.smoke.joint", "http://127.0.0.1:8095"));
        properties.getAdaptive().setGatePolicyFile(System.getProperty("catalog.smoke.policy"));
        CdcNormalizerProperties sources = new CdcNormalizerProperties();
        CdcNormalizerProperties.Source configured = new CdcNormalizerProperties.Source();
        configured.setDatabase("READ_ONLY"); configured.setRoutingKey("catalog-readonly");
        sources.setSources(Collections.singletonMap(sourceId, configured));
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        EmbeddingProvider embeddings = fixture.embeddingProvider("tei", properties);
        try (RestClient es = RestClient.builder(HttpHost.create(properties.getEndpoint())).build()) {
            ElasticsearchMaterialStore store = new ElasticsearchMaterialStore(es, mapper, properties, meters);
            HybridMaterialSearchService baseline = fixture.searchService(properties, store, embeddings, null);
            ReflectionTestUtils.setField(baseline, "sourceRegistry", new CdcSourceRegistry(sources));
            StaticListableBeanFactory beans = new StaticListableBeanFactory();
            beans.addBean("joint", new PythonJointMatcherClient(properties, mapper, meters));
            AdaptiveMaterialSearchService adaptive = new AdaptiveMaterialSearchService(baseline, store,
                new MaterialAttributeValidator(new AttributeExtractor(), properties), new ConfidenceGate(properties, mapper),
                beans.getBeanProvider(JointMatcherClient.class), properties, meters, mapper);
            QueryProcessor processor = fixture.queryProcessor(Collections.emptyList());
            List<Map<String, Object>> rows = new ArrayList<>();
            List<String> queries = new ArrayList<>();
            input.path("queries").forEach(query -> queries.add(query.asText()));
            for (int offset = 0; offset < queries.size(); offset += 4) {
                List<String> chunk = queries.subList(offset, Math.min(offset + 4, queries.size()));
                List<QueryFeatures> features = new ArrayList<>();
                for (String query : chunk) { features.add(processor.process(query, company)); }
                List<AdaptiveQueryResult> results = adaptive.search(company, "catalog-readonly", features);
                for (int i = 0; i < results.size(); i++) {
                    AdaptiveQueryResult result = results.get(i);
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("query", chunk.get(i)); row.put("decision", result.getDecision());
                    row.put("reason", result.getReason()); row.put("features", result.getFeatures());
                    row.put("baselineMaterialId", result.getBaselineMaterialId());
                    List<Map<String, Object>> candidates = new ArrayList<>();
                    for (HybridMaterialCandidate candidate : result.getCandidates()) {
                        MaterialSearchDocument document = candidate.getDocument();
                        candidates.add(Map.of("id", document.getMaterialGoodsId(), "code", document.getMaterialGoodsCode(),
                            "name", document.getMaterialGoodsName(), "units", document.getUnits(), "score", candidate.getScore()));
                    }
                    row.put("candidates", candidates);
                    if (result.getJointOutcome() != null) {
                        assertThat(result.getJointOutcome().isSuccess()).as("Python inference must succeed").isTrue();
                        row.put("probabilities", result.getJointOutcome().getProbabilities());
                    }
                    rows.add(row);
                }
            }
            Path output = Path.of(System.getProperty("catalog.smoke.output", "target/adaptive-catalog-smoke.json"));
            Files.createDirectories(output.toAbsolutePath().getParent());
            mapper.writeValue(output.toFile(), Map.of("sourceId", sourceId, "companyId", company,
                "alias", properties.getReadAlias(), "aliasExpansion", "disabled for read-only diagnostic", "results", rows));
            assertThat(rows).hasSize(queries.size());
            System.out.println("Read-only adaptive catalog diagnostic: " + output + "; queries=" + rows.size());
        } finally {
            if (embeddings instanceof TeiEmbeddingProvider) { ((TeiEmbeddingProvider) embeddings).close(); }
        }
    }
}
