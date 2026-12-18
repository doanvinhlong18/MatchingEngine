package vn.softdreams.materialmatchingservice.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.grpc.Context;
import io.grpc.Deadline;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Component
@ConditionalOnProperty(prefix = "material-matching.search.joint-matcher", name = "enabled", havingValue = "true")
public class PythonJointMatcherClient implements JointMatcherClient {
    private static final Logger latencyLog = LoggerFactory.getLogger("MATERIAL_MATCH_LATENCY");
    private final MaterialSearchProperties.JointMatcher properties;
    private final ObjectMapper mapper;
    private final MeterRegistry meters;
    private final HttpClient http;
    private final URI endpoint;
    private final Semaphore permits;
    private final RerankerCircuitBreaker circuit;
    private final boolean historyEnabled;

    public PythonJointMatcherClient(MaterialSearchProperties search, ObjectMapper mapper, MeterRegistry meters) {
        this.properties = search.getJointMatcher(); this.mapper = mapper; this.meters = meters;
        this.historyEnabled = search.getAdaptive().isHistoryLogEnabled();
        if (properties.getConcurrency() < 1 || properties.getBatchSize() < 1 || properties.getBatchSize() > 32 ||
            properties.getRequestTimeout().isNegative() || properties.getRequestTimeout().isZero() ||
            properties.getQueueTimeout().isNegative()) { throw new IllegalArgumentException("Invalid joint matcher limits"); }
        // Uvicorn serves HTTP/1.1; avoid an h2c Upgrade that it reports as unsupported WebSocket traffic.
        this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(properties.getConnectTimeout()).build();
        this.endpoint = URI.create(properties.getEndpoint().replaceAll("/+$", "") + "/v1/joint-match");
        this.permits = new Semaphore(properties.getConcurrency());
        this.circuit = new RerankerCircuitBreaker(properties);
    }

    @Override
    public List<JointMatchOutcome> match(List<JointMatchRequest> requests) {
        if (requests.isEmpty()) { return Collections.emptyList(); }
        long started = System.nanoTime();
        long budget = properties.getRequestTimeout().toNanos();
        Deadline grpcDeadline = Context.current().getDeadline();
        if (grpcDeadline != null) { budget = Math.min(budget, grpcDeadline.timeRemaining(TimeUnit.NANOSECONDS)); }
        long end = started + Math.max(0, budget);
        boolean acquired = false;
        List<JointMatchOutcome> output = new ArrayList<>();
        try {
            acquired = budget > 0 && permits.tryAcquire(Math.min(budget, properties.getQueueTimeout().toNanos()), TimeUnit.NANOSECONDS);
            MatchingTrace.event("java_wait", Map.of("ms", (System.nanoTime() - started) / 1e6, "acquired", acquired));
            latencyLog.info("stage=joint_admission groups={} acquired={} waitMs={}", requests.size(), acquired,
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
            if (!acquired) { return failures(requests.size(), budget <= 0 ? "deadline_exceeded" : "client_overloaded"); }
            for (int offset = 0; offset < requests.size(); offset += properties.getBatchSize()) {
                List<JointMatchRequest> chunk = requests.subList(offset, Math.min(requests.size(), offset + properties.getBatchSize()));
                long remaining = end - System.nanoTime();
                if (remaining <= 0) { output.addAll(failures(chunk.size(), "deadline_exceeded")); continue; }
                if (!circuit.tryAcquire()) { output.addAll(failures(chunk.size(), "circuit_open")); continue; }
                try {
                    long httpStarted = System.nanoTime();
                    MatchingTrace.event("joint_http_attempt", Map.of("groups", chunk.size()));
                    Map<String, Object> input = payload(chunk);
                    if (historyEnabled) {
                        MatchingHistoryLog.write("MMBERT_HTTP_ATTEMPT", Map.of("chunkIndex", offset / properties.getBatchSize(),
                            "remainingMs", Math.max(0, TimeUnit.NANOSECONDS.toMillis(remaining)), "payload", input,
                            "modelId", properties.getModelId(), "checkpointSha256", properties.getCheckpointSha256()));
                    }
                    HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint).timeout(Duration.ofNanos(remaining))
                        .header("Content-Type", "application/json")
                        .header("X-Request-Timeout-Ms", Long.toString(Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining))))
                        .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(input)));
                    String token = properties.getAuthorizationToken();
                    if (token != null && !token.isEmpty()) { builder.header("Authorization", token.startsWith("Bearer ") ? token : "Bearer " + token); }
                    HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
                    if (historyEnabled) {
                        MatchingHistoryLog.write("MMBERT_HTTP_RESPONSE", Map.of("chunkIndex", offset / properties.getBatchSize(),
                            "status", response.statusCode(), "queryIds", chunk.stream().map(JointMatchRequest::getQueryId)
                                .collect(java.util.stream.Collectors.toList()),
                            "httpMs", (System.nanoTime() - httpStarted) / 1e6));
                    }
                    MatchingTrace.event("joint_http", Map.of("ms", (System.nanoTime() - httpStarted) / 1e6,
                        "groups", chunk.size(), "status", response.statusCode()));
                    latencyLog.info("stage=joint_http groups={} status={} httpMs={}", chunk.size(), response.statusCode(),
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - httpStarted));
                    if (response.statusCode() != 200) {
                        circuit.recordFailure();
                        output.addAll(failures(chunk.size(), "http_" + response.statusCode()));
                    } else {
                        List<JointMatchOutcome> outcomes = parse(response.body(), chunk);
                        if (outcomes.stream().allMatch(JointMatchOutcome::isSuccess)) { circuit.recordSuccess(); }
                        else { circuit.recordFailure(); }
                        long none = outcomes.stream().filter(JointMatchOutcome::isSuccess)
                            .filter(JointMatchOutcome::isNone).count();
                        long failed = outcomes.stream().filter(value -> !value.isSuccess()).count();
                        latencyLog.info("stage=joint_outcome groups={} selected={} none={} failed={} modelId={}",
                            outcomes.size(), outcomes.size() - none - failed, none, failed, properties.getModelId());
                        output.addAll(outcomes);
                    }
                } catch (HttpTimeoutException error) {
                    circuit.recordFailure(); output.addAll(failures(chunk.size(), "timeout"));
                } catch (InterruptedException error) {
                    circuit.recordFailure(); throw error;
                } catch (Exception error) {
                    circuit.recordFailure(); output.addAll(failures(chunk.size(), "invalid_response_or_network"));
                }
            }
            return output;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            output.addAll(failures(requests.size() - output.size(), "interrupted"));
            return output;
        } finally {
            if (acquired) { permits.release(); }
            meters.timer("material_matching.joint.batch.latency").record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
        }
    }

    private Map<String, Object> payload(List<JointMatchRequest> requests) {
        List<Map<String, Object>> groups = new ArrayList<>();
        for (JointMatchRequest request : requests) {
            Map<String, Object> group = new LinkedHashMap<>();
            group.put("query_id", request.getQueryId()); group.put("query", Map.of("name", request.getQuery()));
            List<Map<String, Object>> candidates = new ArrayList<>();
            for (MaterialSearchDocument document : request.getCandidates()) {
                Map<String, Object> candidate = new LinkedHashMap<>();
                candidate.put("id", document.getMaterialGoodsId()); candidate.put("name", document.getMaterialGoodsName());
                candidate.put("unit", mainUnit(document)); candidates.add(candidate);
            }
            group.put("candidates", candidates); groups.add(group);
        }
        return Map.of("schema_version", "joint-match.v1", "groups", groups);
    }

    public static String mainUnit(MaterialSearchDocument document) {
        List<String> names = new ArrayList<>();
        for (MaterialSearchUnit unit : document.getUnits()) {
            if (unit.isMainUnit() && unit.getUnitName() != null && !unit.getUnitName().trim().isEmpty()) {
                String name = unit.getUnitName().trim(); if (!names.contains(name)) { names.add(name); }
            }
        }
        return names.size() == 1 ? names.get(0) : null;
    }

    private List<JointMatchOutcome> parse(String body, List<JointMatchRequest> requests) throws Exception {
        JsonNode root = mapper.readTree(body), rows = root.path("results");
        if (!"joint-match.v1".equals(root.path("schema_version").asText()) || !rows.isArray() || rows.size() != requests.size()) {
            throw new IllegalArgumentException("Invalid joint response batch");
        }
        for (String kind : List.of("queue_ms", "inference_ms")) {
            double elapsed = root.path("timings").path(kind).asDouble();
            if (Double.isFinite(elapsed) && elapsed >= 0) {
                MatchingTrace.event("python_" + kind, Map.of("ms", elapsed, "groups", requests.size()));
                meters.timer("material_matching.joint.service", "stage", kind)
                    .record((long) (elapsed * 1_000_000), TimeUnit.NANOSECONDS);
                latencyLog.info("stage=joint_python_timing kind={} groups={} valueMs={} modelId={}",
                    kind, requests.size(), elapsed, properties.getModelId());
            }
        }
        Map<String, JsonNode> byId = new HashMap<>();
        for (JsonNode row : rows) {
            if (!row.path("query_id").isTextual() || byId.put(row.path("query_id").asText(), row) != null) {
                throw new IllegalArgumentException("Duplicate response query");
            }
        }
        List<JointMatchOutcome> output = new ArrayList<>();
        for (JointMatchRequest request : requests) {
            try {
                JsonNode row = byId.get(request.getQueryId());
                if (row == null || !properties.getModelId().equals(row.path("model_id").asText()) ||
                    !properties.getCheckpointSha256().equals(row.path("checkpoint_sha256").asText()) || row.path("candidate_ids").size() != 5) {
                    throw new IllegalArgumentException("Joint identity mismatch");
                }
                for (int i = 0; i < 5; i++) {
                    if (!request.getCandidates().get(i).getMaterialGoodsId().equals(row.path("candidate_ids").path(i).asText())) {
                        throw new IllegalArgumentException("Candidate order mismatch");
                    }
                }
                if (!row.path("failure_reason").isNull() && row.has("failure_reason")) {
                    output.add(JointMatchOutcome.failure("deadline_exceeded".equals(row.path("failure_reason").asText())
                        ? "deadline_exceeded" : "service_error")); continue;
                }
                List<Double> logits = numbers(row.path("logits")), probabilities = numbers(row.path("probabilities"));
                if (Math.abs(probabilities.stream().mapToDouble(Double::doubleValue).sum() - 1d) > 1e-4) {
                    throw new IllegalArgumentException("Invalid probability sum");
                }
                double maximum = logits.stream().mapToDouble(Double::doubleValue).max().orElseThrow();
                double denominator = logits.stream().mapToDouble(value -> Math.exp(value - maximum)).sum();
                int winner = 0;
                for (int i = 0; i < 6; i++) {
                    double p = probabilities.get(i);
                    if (p < 0 || p > 1 || Math.abs(p - Math.exp(logits.get(i) - maximum) / denominator) > 1e-4) {
                        throw new IllegalArgumentException("Invalid softmax");
                    }
                    if (p > probabilities.get(winner)) { winner = i; }
                }
                boolean none = winner == 5;
                JsonNode index = row.path("selected_index");
                if (!(none ? "NONE" : "SELECT").equals(row.path("raw_decision").asText()) ||
                    (none ? !index.isNull() : !index.isIntegralNumber() || !index.canConvertToInt() || index.asInt(-1) != winner)) {
                    throw new IllegalArgumentException("Joint decision mismatch");
                }
                output.add(JointMatchOutcome.success(logits, probabilities, winner));
            } catch (IllegalArgumentException error) { output.add(JointMatchOutcome.failure("invalid_response")); }
        }
        return output;
    }

    private static List<Double> numbers(JsonNode values) {
        if (!values.isArray() || values.size() != 6) { throw new IllegalArgumentException("Expected six scores"); }
        List<Double> result = new ArrayList<>();
        for (JsonNode value : values) {
            if (!value.isNumber() || !Double.isFinite(value.asDouble())) { throw new IllegalArgumentException("Invalid score"); }
            result.add(value.asDouble());
        }
        return result;
    }
    private List<JointMatchOutcome> failures(int count, String reason) {
        latencyLog.warn("stage=joint_fallback groups={} reason={}", count, reason);
        meters.counter("material_matching.joint.fallback", "reason", reason).increment(count);
        return Collections.nCopies(count, JointMatchOutcome.failure(reason));
    }
}
