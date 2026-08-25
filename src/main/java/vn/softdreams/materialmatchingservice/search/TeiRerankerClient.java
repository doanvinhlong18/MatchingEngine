package vn.softdreams.materialmatchingservice.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.annotation.PreDestroy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "material-matching.search.reranker", name = "enabled", havingValue = "true")
public class TeiRerankerClient implements RerankerClient {
    private final MaterialSearchProperties.Reranker properties;
    private final ObjectMapper objectMapper;
    private final MeterRegistry meterRegistry;
    private final ExecutorService executor;
    private final HttpClient client;
    private final URI endpoint;
    private final RerankerCircuitBreaker circuitBreaker;
    private final AtomicInteger circuitState;

    public TeiRerankerClient(MaterialSearchProperties searchProperties, ObjectMapper objectMapper, MeterRegistry meterRegistry) {
        this.properties = searchProperties.getReranker();
        this.objectMapper = objectMapper;
        this.meterRegistry = meterRegistry;
        this.executor = Executors.newFixedThreadPool(Math.max(1, properties.getConcurrency()), runnable -> {
            Thread thread = new Thread(runnable, "tei-reranker");
            thread.setDaemon(true);
            return thread;
        });
        this.client = HttpClient.newBuilder()
            .connectTimeout(positive(properties.getConnectTimeout(), Duration.ofSeconds(2)))
            .version(HttpClient.Version.HTTP_1_1)
            .build();
        this.endpoint = endpoint(properties.getEndpoint());
        this.circuitBreaker = new RerankerCircuitBreaker(properties);
        this.circuitState = meterRegistry.gauge("material_matching.reranker.circuit_state", new AtomicInteger());
        updateCircuitState();
    }

    @Override
    public List<RerankOutcome> rerank(List<RerankRequest> requests) {
        List<CompletableFuture<RerankOutcome>> futures = new ArrayList<>(requests.size());
        for (RerankRequest request : requests) {
            futures.add(CompletableFuture.supplyAsync(() -> one(request), executor));
        }
        List<RerankOutcome> output = new ArrayList<>(requests.size());
        for (CompletableFuture<RerankOutcome> future : futures) {
            try { output.add(future.join()); }
            catch (RuntimeException error) { output.add(failure("client_error")); }
        }
        return output;
    }

    private RerankOutcome one(RerankRequest request) {
        long started = System.nanoTime();
        if (!circuitBreaker.tryAcquire()) {
            meterRegistry.counter("material_matching.reranker.circuit_rejected").increment();
            updateCircuitState();
            return failure("circuit_open");
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("query", request.getQuery());
            payload.put("texts", request.getTexts());
            payload.put("raw_scores", false);
            payload.put("return_text", false);
            payload.put("truncate", true);
            payload.put("truncation_direction", "right");
            HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint)
                .timeout(positive(properties.getRequestTimeout(), Duration.ofSeconds(5)))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)));
            String token = properties.getAuthorizationToken();
            if (token != null && !token.trim().isEmpty()) {
                builder.header("Authorization", token.startsWith("Bearer ") ? token : "Bearer " + token);
            }
            HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                if (isTransient(response.statusCode())) { recordFailure(); } else { recordSuccess(); }
                return failure("http_" + response.statusCode());
            }
            RerankOutcome parsed = parse(response.body(), request.getTexts().size());
            recordSuccess();
            meterRegistry.counter("material_matching.reranker.request", "outcome", "success").increment();
            return parsed;
        } catch (HttpTimeoutException error) {
            recordFailure();
            return failure("timeout");
        } catch (IOException error) {
            recordFailure();
            return failure("network");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            recordFailure();
            return failure("interrupted");
        } catch (Exception error) {
            recordFailure();
            return failure("invalid_response");
        } finally {
            meterRegistry.timer("material_matching.reranker.latency")
                .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
        }
    }

    private RerankOutcome parse(String body, int expected) throws Exception {
        JsonNode root = objectMapper.readTree(body);
        JsonNode rows = root.isArray() ? root : root.path("ranks");
        if (!rows.isArray() || rows.size() != expected) { throw new IllegalArgumentException("invalid rerank result count"); }
        List<Double> scores = new ArrayList<>();
        for (int i = 0; i < expected; i++) { scores.add(null); }
        for (JsonNode row : rows) {
            JsonNode indexNode = row.get("index"); JsonNode scoreNode = row.get("score");
            if (indexNode == null || !indexNode.canConvertToInt() || scoreNode == null || !scoreNode.isNumber()) {
                throw new IllegalArgumentException("rerank result requires index and score");
            }
            int index = indexNode.intValue(); double score = scoreNode.doubleValue();
            if (index < 0 || index >= expected || scores.get(index) != null || !Double.isFinite(score)) {
                throw new IllegalArgumentException("invalid rerank index or score");
            }
            scores.set(index, score);
        }
        if (scores.contains(null)) { throw new IllegalArgumentException("missing rerank index"); }
        return RerankOutcome.success(scores);
    }

    private RerankOutcome failure(String reason) {
        meterRegistry.counter("material_matching.reranker.request", "outcome", "fallback", "reason", reason).increment();
        return RerankOutcome.failure(reason);
    }

    private void recordSuccess() {
        RerankerCircuitBreaker.State before = circuitBreaker.getState();
        circuitBreaker.recordSuccess();
        recordTransition(before, circuitBreaker.getState());
    }

    private void recordFailure() {
        RerankerCircuitBreaker.State before = circuitBreaker.getState();
        circuitBreaker.recordFailure();
        recordTransition(before, circuitBreaker.getState());
    }

    private void recordTransition(RerankerCircuitBreaker.State before, RerankerCircuitBreaker.State after) {
        if (before != after) {
            meterRegistry.counter("material_matching.reranker.circuit_transition",
                "from", before.name().toLowerCase(), "to", after.name().toLowerCase()).increment();
        }
        updateCircuitState();
    }

    private void updateCircuitState() {
        if (circuitState != null) { circuitState.set(circuitBreaker.getState().ordinal()); }
    }

    private static boolean isTransient(int status) {
        return status == 408 || status == 429 || status >= 500;
    }

    private static URI endpoint(String base) {
        if (base == null || base.trim().isEmpty()) { throw new IllegalArgumentException("TEI reranker endpoint is required"); }
        return URI.create(base.trim().replaceAll("/+$", "") + "/rerank");
    }

    private static Duration positive(Duration value, Duration fallback) {
        return value == null || value.isZero() || value.isNegative() ? fallback : value;
    }

    @PreDestroy
    public void close() { executor.shutdownNow(); }
}
