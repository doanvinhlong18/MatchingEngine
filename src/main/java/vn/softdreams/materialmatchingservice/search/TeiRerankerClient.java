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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "material-matching.search.reranker", name = "enabled", havingValue = "true")
public class TeiRerankerClient implements RerankerClient {
    private static final Logger latencyLog = LoggerFactory.getLogger("MATERIAL_MATCH_LATENCY");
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
        if (properties.getConcurrency() < 1) {
            throw new IllegalArgumentException("material-matching.search.reranker.concurrency must be positive");
        }
        this.objectMapper = objectMapper;
        this.meterRegistry = meterRegistry;
        this.executor = Executors.newFixedThreadPool(properties.getConcurrency(), runnable -> {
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
        long batchStarted = System.nanoTime();
        List<CompletableFuture<TimedOutcome>> futures = new ArrayList<>(requests.size());
        for (RerankRequest request : requests) {
            long submitted = System.nanoTime();
            futures.add(CompletableFuture.supplyAsync(() -> {
                long executionStarted = System.nanoTime();
                TimedOutcome timed = new TimedOutcome();
                timed.queueMs = elapsedMs(submitted, executionStarted);
                timed.outcome = one(request, timed);
                timed.serviceMs = elapsedMs(executionStarted, System.nanoTime());
                return timed;
            }, executor));
        }
        List<RerankOutcome> output = new ArrayList<>(requests.size());
        long queueTotal = 0, queueMin = Long.MAX_VALUE, queueMax = 0;
        long serviceTotal = 0, serviceMin = Long.MAX_VALUE, serviceMax = 0;
        long httpTotal = 0, httpMin = Long.MAX_VALUE, httpMax = 0;
        int successes = 0, timeouts = 0;
        Map<String, Integer> failures = new LinkedHashMap<>();
        for (CompletableFuture<TimedOutcome> future : futures) {
            TimedOutcome timed;
            try { timed = future.join(); }
            catch (RuntimeException error) {
                timed = new TimedOutcome();
                timed.outcome = failure("client_error");
            }
            output.add(timed.outcome);
            queueTotal += timed.queueMs;
            queueMin = Math.min(queueMin, timed.queueMs);
            queueMax = Math.max(queueMax, timed.queueMs);
            serviceTotal += timed.serviceMs;
            serviceMin = Math.min(serviceMin, timed.serviceMs);
            serviceMax = Math.max(serviceMax, timed.serviceMs);
            httpTotal += timed.httpMs;
            httpMin = Math.min(httpMin, timed.httpMs);
            httpMax = Math.max(httpMax, timed.httpMs);
            if (timed.outcome.isSuccess()) { successes++; }
            else {
                String reason = timed.outcome.getFailureReason();
                failures.merge(reason, 1, Integer::sum);
                if ("timeout".equals(reason)) { timeouts++; }
            }
        }
        int count = requests.size();
        if (count > 0) {
            latencyLog.info("stage=reranker count={} concurrency={} success={} timeout={} failures={} queueMinMs={} queueAvgMs={} queueMaxMs={} serviceMinMs={} serviceAvgMs={} serviceMaxMs={} httpMinMs={} httpAvgMs={} httpMaxMs={} totalMs={}",
                count, properties.getConcurrency(), successes, timeouts, failures,
                queueMin, queueTotal / count, queueMax, serviceMin, serviceTotal / count, serviceMax,
                httpMin, httpTotal / count, httpMax, elapsedMs(batchStarted, System.nanoTime()));
        }
        return output;
    }

    private static long elapsedMs(long started, long ended) {
        return TimeUnit.NANOSECONDS.toMillis(ended - started);
    }

    private static class TimedOutcome {
        private RerankOutcome outcome;
        private long queueMs;
        private long serviceMs;
        private long httpMs;
    }

    private RerankOutcome one(RerankRequest request, TimedOutcome timed) {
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
            long httpStarted = System.nanoTime();
            HttpResponse<String> response;
            try { response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString()); }
            finally { timed.httpMs = elapsedMs(httpStarted, System.nanoTime()); }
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
