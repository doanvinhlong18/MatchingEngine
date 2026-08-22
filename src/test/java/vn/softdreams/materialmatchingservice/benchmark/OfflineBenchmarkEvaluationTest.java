package vn.softdreams.materialmatchingservice.benchmark;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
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
import vn.softdreams.materialmatchingservice.retrieval.CandidateUnionService;
import vn.softdreams.materialmatchingservice.retrieval.ExactRetriever;
import vn.softdreams.materialmatchingservice.retrieval.FuzzyRetriever;
import vn.softdreams.materialmatchingservice.retrieval.TokenSetRetriever;

/**
 * Runs the production Phase-1 scorer against JSON-only benchmark data.
 *
 * No Spring context, datasource, company data, HTTP or gRPC is used. The database-backed candidate
 * pool and alias repository are replaced by the supplied JSON files; QueryProcessor and all three
 * retrievers are the same classes used by MaterialMatchingGrpcServiceImpl.
 */
class OfflineBenchmarkEvaluationTest {

    private final ObjectMapper objectMapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    @Test
    void evaluateMockCatalog() throws Exception {
        Assumptions.assumeTrue(
            hasProperty("benchmark.catalog") && hasProperty("benchmark.queries") &&
            hasProperty("benchmark.aliases") && hasProperty("benchmark.output"),
            "Offline benchmark is opt-in; provide all -Dbenchmark.* paths"
        );
        Path catalogPath = requiredPath("benchmark.catalog");
        Path queriesPath = requiredPath("benchmark.queries");
        Path aliasesPath = requiredPath("benchmark.aliases");
        Path outputPath = Paths.get(requiredProperty("benchmark.output")).toAbsolutePath().normalize();
        int topK = Integer.parseInt(System.getProperty("benchmark.topK", "5"));
        if (topK < 1) {
            throw new IllegalArgumentException("benchmark.topK must be positive");
        }

        List<MaterialGoodsCandidateRow> pool = readCatalog(catalogPath);
        List<MaterialAlias> aliases = readAliases(aliasesPath);
        JsonNode queries = objectMapper.readTree(queriesPath.toFile());
        if (!queries.isArray() || queries.size() == 0) {
            throw new IllegalArgumentException("Benchmark queries must be a non-empty JSON array: " + queriesPath);
        }
        if (pool.isEmpty()) {
            throw new IllegalArgumentException("Mock catalog must not be empty: " + catalogPath);
        }

        UUID offlineCompanyId = UUID.fromString("00000000-0000-0000-0000-000000000001");
        MaterialAliasRepository aliasRepository = mock(MaterialAliasRepository.class);
        when(aliasRepository.findApplicableAliases(any(UUID.class))).thenReturn(aliases);
        QueryProcessor queryProcessor = newQueryProcessor(aliasRepository);
        CandidateUnionService unionService = newCandidateUnionService();

        MetricBucket overall = new MetricBucket();
        Map<String, MetricBucket> byDifficulty = new LinkedHashMap<>();
        List<Map<String, Object>> results = new ArrayList<>();

        for (JsonNode query : queries) {
            String queryId = requiredText(query, "queryId");
            String rawDescription = requiredText(query, "rawDescription");
            UUID expectedId = UUID.fromString(requiredText(query, "expectedMaterialGoodsId"));
            String difficulty = query.path("difficulty").asText("UNSPECIFIED");

            QueryFeatures features = queryProcessor.process(rawDescription, offlineCompanyId);
            List<Candidate> candidates = unionService.union(features, pool, topK);
            int expectedRank = rankOf(candidates, expectedId);
            overall.add(expectedRank);
            byDifficulty.computeIfAbsent(difficulty, ignored -> new MetricBucket()).add(expectedRank);

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("queryId", queryId);
            row.put("rawDescription", rawDescription);
            row.put("difficulty", difficulty);
            row.put("expectedMaterialGoodsId", expectedId.toString());
            row.put("expectedMaterialGoodsCode", query.path("expectedMaterialGoodsCode").asText(null));
            row.put("expectedMaterialGoodsName", query.path("expectedMaterialGoodsName").asText(null));
            row.put("expectedRank", expectedRank == 0 ? null : expectedRank);
            row.put("correctAt1", expectedRank == 1);
            row.put("topCandidates", candidateRows(candidates));
            results.add(row);
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("mode", "OFFLINE_MOCK_CATALOG");
        summary.put("databaseUsed", false);
        summary.put("productionScorerClassesUsed", Arrays.asList(
            QueryProcessor.class.getSimpleName(),
            ExactRetriever.class.getSimpleName(),
            TokenSetRetriever.class.getSimpleName(),
            FuzzyRetriever.class.getSimpleName(),
            CandidateUnionService.class.getSimpleName()
        ));
        summary.put("catalog", catalogPath.toString());
        summary.put("queries", queriesPath.toString());
        summary.put("aliases", aliasesPath.toString());
        summary.put("catalogSize", pool.size());
        summary.put("queryCount", queries.size());
        summary.put("aliasCount", aliases.size());
        summary.put("topK", topK);
        summary.putAll(overall.toMap(topK));

        Map<String, Object> difficultyMetrics = new LinkedHashMap<>();
        byDifficulty.forEach((difficulty, bucket) -> difficultyMetrics.put(difficulty, bucket.toMap(topK)));
        summary.put("byDifficulty", difficultyMetrics);

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("summary", summary);
        report.put("results", results);
        Path parent = outputPath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        objectMapper.writeValue(outputPath.toFile(), report);
        System.out.println(objectMapper.writeValueAsString(summary));
        System.out.println("Offline benchmark report: " + outputPath);
    }

    private List<MaterialGoodsCandidateRow> readCatalog(Path path) throws Exception {
        JsonNode rows = objectMapper.readTree(path.toFile());
        if (!rows.isArray()) {
            throw new IllegalArgumentException("Catalog must be a JSON array: " + path);
        }
        List<MaterialGoodsCandidateRow> result = new ArrayList<>();
        for (JsonNode row : rows) {
            result.add(
                new MaterialGoodsCandidateRow(
                    UUID.fromString(requiredText(row, "id")),
                    requiredText(row, "materialGoodsCode"),
                    requiredText(row, "materialGoodsName")
                )
            );
        }
        return result;
    }

    private List<MaterialAlias> readAliases(Path path) throws Exception {
        JsonNode rows = objectMapper.readTree(path.toFile());
        if (!rows.isArray()) {
            throw new IllegalArgumentException("Aliases must be a JSON array: " + path);
        }
        List<MaterialAlias> result = new ArrayList<>();
        for (JsonNode row : rows) {
            MaterialAlias alias = new MaterialAlias();
            alias.setId(UUID.fromString(requiredText(row, "id")));
            alias.setAlias(requiredText(row, "alias"));
            alias.setCanonicalValue(requiredText(row, "canonicalValue"));
            alias.setAliasType(row.path("aliasType").asText(null));
            alias.setConfidence(row.path("confidence").isNumber() ? row.path("confidence").asDouble() : null);
            alias.setSource(row.path("source").asText("BENCHMARK"));
            alias.setCreatedDate(LocalDateTime.now());
            result.add(alias);
        }
        return result;
    }

    private QueryProcessor newQueryProcessor(MaterialAliasRepository aliasRepository) {
        QueryProcessor processor = new QueryProcessor();
        ReflectionTestUtils.setField(processor, "queryNormalizer", new QueryNormalizer());
        AliasExpander aliasExpander = new AliasExpander();
        ReflectionTestUtils.setField(aliasExpander, "materialAliasRepository", aliasRepository);
        ReflectionTestUtils.setField(processor, "aliasExpander", aliasExpander);
        ReflectionTestUtils.setField(processor, "unitNormalizer", new UnitNormalizer());
        ReflectionTestUtils.setField(processor, "attributeExtractor", new AttributeExtractor());
        return processor;
    }

    private CandidateUnionService newCandidateUnionService() {
        CandidateUnionService unionService = new CandidateUnionService();
        QueryNormalizer normalizer = new QueryNormalizer();
        ExactRetriever exactRetriever = new ExactRetriever();
        TokenSetRetriever tokenSetRetriever = new TokenSetRetriever();
        FuzzyRetriever fuzzyRetriever = new FuzzyRetriever();
        ReflectionTestUtils.setField(exactRetriever, "queryNormalizer", normalizer);
        ReflectionTestUtils.setField(tokenSetRetriever, "queryNormalizer", normalizer);
        ReflectionTestUtils.setField(fuzzyRetriever, "queryNormalizer", normalizer);
        ReflectionTestUtils.setField(unionService, "exactRetriever", exactRetriever);
        ReflectionTestUtils.setField(unionService, "tokenSetRetriever", tokenSetRetriever);
        ReflectionTestUtils.setField(unionService, "fuzzyRetriever", fuzzyRetriever);
        return unionService;
    }

    private int rankOf(List<Candidate> candidates, UUID expectedId) {
        for (int index = 0; index < candidates.size(); index++) {
            if (expectedId.equals(candidates.get(index).getMaterialGoodsId())) {
                return index + 1;
            }
        }
        return 0;
    }

    private List<Map<String, Object>> candidateRows(List<Candidate> candidates) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int index = 0; index < candidates.size(); index++) {
            Candidate candidate = candidates.get(index);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("rank", index + 1);
            row.put("materialGoodsId", candidate.getMaterialGoodsId().toString());
            row.put("materialGoodsCode", candidate.getMaterialGoodsCode());
            row.put("materialGoodsName", candidate.getMaterialGoodsName());
            row.put("score", round(candidate.getScore(), 6));
            row.put("source", candidate.getSource().name());
            rows.add(row);
        }
        return rows;
    }

    private Path requiredPath(String property) {
        Path path = Paths.get(requiredProperty(property)).toAbsolutePath().normalize();
        if (!Files.isRegularFile(path)) {
            throw new IllegalArgumentException(property + " does not point to a file: " + path);
        }
        return path;
    }

    private String requiredProperty(String name) {
        String value = System.getProperty(name);
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException("Missing JVM property -D" + name);
        }
        return value;
    }

    private boolean hasProperty(String name) {
        String value = System.getProperty(name);
        return value != null && !value.trim().isEmpty();
    }

    private String requiredText(JsonNode node, String field) {
        String value = node.path(field).asText(null);
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException("Missing field '" + field + "' in: " + node);
        }
        return value;
    }

    private static double percent(int numerator, int denominator) {
        return denominator == 0 ? 0 : round(100.0 * numerator / denominator, 2);
    }

    private static double round(double value, int scale) {
        double factor = Math.pow(10, scale);
        return Math.round(value * factor) / factor;
    }

    private static final class MetricBucket {
        private int count;
        private int correctAt1;
        private int foundAtK;
        private double reciprocalRankSum;

        void add(int rank) {
            count++;
            if (rank == 1) {
                correctAt1++;
            }
            if (rank > 0) {
                foundAtK++;
                reciprocalRankSum += 1.0 / rank;
            }
        }

        Map<String, Object> toMap(int topK) {
            Map<String, Object> values = new LinkedHashMap<>();
            values.put("queryCount", count);
            values.put("correctAt1", correctAt1);
            values.put("accuracyAt1Pct", percent(correctAt1, count));
            values.put("foundAt" + topK, foundAtK);
            values.put("recallAt" + topK + "Pct", percent(foundAtK, count));
            values.put("mrrAt" + topK, count == 0 ? 0 : round(reciprocalRankSum / count, 4));
            return values;
        }
    }
}
