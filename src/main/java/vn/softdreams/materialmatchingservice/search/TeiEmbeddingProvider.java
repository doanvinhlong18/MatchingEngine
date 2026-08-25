package vn.softdreams.materialmatchingservice.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import javax.annotation.PreDestroy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnExpression("${material-matching.search.embedding.enabled:false} && '${material-matching.search.embedding.provider:local-onnx}' == 'tei'")
public class TeiEmbeddingProvider implements EmbeddingProvider {
    private final MaterialSearchProperties.Embedding properties;
    private final ObjectMapper objectMapper;
    private final MeterRegistry meterRegistry;
    private final ExecutorService executor;
    private final HttpClient client;
    private final URI embedEndpoint;
    private final Semaphore permits;

    public TeiEmbeddingProvider(MaterialSearchProperties searchProperties, ObjectMapper objectMapper, MeterRegistry meterRegistry) {
        this.properties = searchProperties.getEmbedding();
        this.objectMapper = objectMapper;
        this.meterRegistry = meterRegistry;
        this.embedEndpoint = endpoint(properties.getEndpoint());
        this.executor = Executors.newFixedThreadPool(Math.max(1, properties.getConcurrency()), runnable -> {
            Thread thread = new Thread(runnable, "tei-embedding");
            thread.setDaemon(true);
            return thread;
        });
        this.client = HttpClient.newBuilder()
            .connectTimeout(positive(properties.getConnectTimeout(), Duration.ofSeconds(2)))
            .executor(executor)
            .version(HttpClient.Version.HTTP_1_1)
            .build();
        this.permits = new Semaphore(Math.max(1, properties.getConcurrency()));
    }

    @Override
    public List<float[]> embedQueries(List<String> texts) {
        return embed(texts, "query: ", "query");
    }

    @Override
    public List<float[]> embedPassages(List<String> texts) {
        return embed(texts, "passage: ", "passage");
    }

    private List<float[]> embed(List<String> texts, String prefix, String kind) {
        if (texts == null || texts.isEmpty()) { return new ArrayList<>(); }
        List<float[]> output = new ArrayList<>(texts.size());
        int batchSize = Math.max(1, properties.getBatchSize());
        for (int from = 0; from < texts.size(); from += batchSize) {
            int to = Math.min(texts.size(), from + batchSize);
            List<String> batch = new ArrayList<>(to - from);
            for (int i = from; i < to; i++) {
                batch.add(prefix + (texts.get(i) == null ? "" : texts.get(i).trim()));
            }
            output.addAll(request(batch, kind));
        }
        return output;
    }

    private List<float[]> request(List<String> inputs, String kind) {
        long started = System.nanoTime();
        boolean acquired = false;
        try {
            permits.acquire();
            acquired = true;
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("inputs", inputs);
            payload.put("truncate", true);
            payload.put("normalize", true);
            HttpRequest.Builder request = HttpRequest.newBuilder(embedEndpoint)
                .timeout(positive(properties.getRequestTimeout(), Duration.ofSeconds(30)))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)));
            String token = properties.getAuthorizationToken();
            if (token != null && !token.trim().isEmpty()) {
                request.header("Authorization", token.startsWith("Bearer ") ? token : "Bearer " + token);
            }
            HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new TeiEmbeddingException("TEI /embed returned HTTP " + response.statusCode(), response.statusCode());
            }
            return parse(response.body(), inputs.size());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TeiEmbeddingException("TEI embedding request interrupted", e);
        } catch (TeiEmbeddingException e) {
            throw e;
        } catch (Exception e) {
            throw new TeiEmbeddingException("TEI embedding request failed", e);
        } finally {
            if (acquired) { permits.release(); }
            meterRegistry.timer("material_matching.embedding.inference", "kind", kind, "provider", "tei")
                .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
        }
    }

    private List<float[]> parse(String body, int expectedCount) throws Exception {
        JsonNode root = objectMapper.readTree(body);
        if (!root.isArray() || root.size() != expectedCount) {
            throw new TeiEmbeddingException("TEI returned an invalid vector count; expected " + expectedCount, 422);
        }
        List<float[]> vectors = new ArrayList<>(expectedCount);
        for (JsonNode vectorNode : root) {
            if (!vectorNode.isArray() || vectorNode.size() != properties.getDimensions()) {
                throw new TeiEmbeddingException(
                    "TEI returned an invalid embedding dimension; expected " + properties.getDimensions(), 422);
            }
            float[] vector = new float[vectorNode.size()];
            double norm = 0d;
            for (int i = 0; i < vector.length; i++) {
                float value = vectorNode.get(i).floatValue();
                if (!Float.isFinite(value)) { throw new TeiEmbeddingException("TEI returned a non-finite embedding value", 422); }
                vector[i] = value;
                norm += value * value;
            }
            if (norm == 0d) { throw new TeiEmbeddingException("TEI returned a zero-norm embedding", 422); }
            vectors.add(vector);
        }
        return vectors;
    }

    private static URI endpoint(String baseUrl) {
        if (baseUrl == null || baseUrl.trim().isEmpty()) { throw new IllegalArgumentException("TEI endpoint is required"); }
        String base = baseUrl.trim().replaceAll("/+$", "");
        return URI.create(base + "/embed");
    }

    private static Duration positive(Duration value, Duration fallback) {
        return value == null || value.isZero() || value.isNegative() ? fallback : value;
    }

    @Override
    public String modelId() { return properties.getModelId(); }

    @Override
    public int dimensions() { return properties.getDimensions(); }

    @PreDestroy
    public void close() { executor.shutdownNow(); }
}
