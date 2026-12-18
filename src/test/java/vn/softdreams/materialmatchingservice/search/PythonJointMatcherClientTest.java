package vn.softdreams.materialmatchingservice.search;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class PythonJointMatcherClientTest {
    @Test
    void historyCapturesTheExactHttpPayloadAndCandidateOrder() throws Exception {
        properties.getAdaptive().setHistoryLogEnabled(true);
        AtomicReference<JsonNode> received = new AtomicReference<>();
        start(exchange -> {
            JsonNode body = mapper.readTree(exchange.getRequestBody()); received.set(body);
            respond(exchange, Map.of("schema_version", "joint-match.v1", "results", List.of(row(body.path("groups").get(0), 5))));
        });
        try (HistoryLogCapture capture = new HistoryLogCapture()) {
            assertThat(client().match(List.of(request("q3"))).get(0).isNone()).isTrue();
            JsonNode attempt = capture.events("MMBERT_HTTP_ATTEMPT").get(0);
            assertThat(attempt.path("payload")).isEqualTo(received.get());
            assertThat(attempt.path("checkpointSha256").asText()).isEqualTo(properties.getJointMatcher().getCheckpointSha256());
            JsonNode response = capture.events("MMBERT_HTTP_RESPONSE").get(0);
            assertThat(response.path("status").asInt()).isEqualTo(200);
            assertThat(response.path("queryIds").get(0).asText()).isEqualTo("q3");
        }
    }

    private final ObjectMapper mapper = new ObjectMapper();
    private final MaterialSearchProperties properties = new MaterialSearchProperties();
    private HttpServer server;
    private java.util.concurrent.ExecutorService httpWorkers;

    @AfterEach void close() { if (server != null) { server.stop(0); } if(httpWorkers!=null) { httpWorkers.shutdownNow(); } }

    @Test
    void fourConcurrentRequestsAreAdmittedAndChunkFivePreservesMapping() throws Exception {
        java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(4);
        java.util.concurrent.CountDownLatch release=new java.util.concurrent.CountDownLatch(1);
        AtomicInteger calls=new AtomicInteger();
        start(exchange->{
            JsonNode groups=mapper.readTree(exchange.getRequestBody()).path("groups");
            assertThat(groups.size()).isEqualTo(5);calls.incrementAndGet();entered.countDown();
            try { release.await(5,java.util.concurrent.TimeUnit.SECONDS); }
            catch(InterruptedException e) { Thread.currentThread().interrupt(); }
            List<Map<String,Object>> rows=new ArrayList<>();
            for(int i=4;i>=0;i--) { rows.add(row(groups.get(i),i)); }
            respond(exchange,Map.of("schema_version","joint-match.v1","results",rows));
        });
        properties.getJointMatcher().setConcurrency(4);properties.getJointMatcher().setBatchSize(5);
        PythonJointMatcherClient shared=client();
        java.util.concurrent.ExecutorService workers=java.util.concurrent.Executors.newFixedThreadPool(4);
        List<java.util.concurrent.Future<List<JointMatchOutcome>>> results=new ArrayList<>();
        try {
            for(int n=0;n<4;n++) { final int request=n;results.add(workers.submit(()->{
                List<JointMatchRequest> groups=new ArrayList<>();
                for(int i=0;i<5;i++) { groups.add(request("r"+request+"q"+i)); }
                return shared.match(groups);
            })); }
            assertThat(entered.await(3,java.util.concurrent.TimeUnit.SECONDS)).isTrue();release.countDown();
            for(java.util.concurrent.Future<List<JointMatchOutcome>> f:results) {
                assertThat(f.get(3,java.util.concurrent.TimeUnit.SECONDS)).extracting(JointMatchOutcome::getSelectedIndex)
                    .containsExactly(0,1,2,3,4);
            }
            assertThat(calls.get()).isEqualTo(4);
        } finally { release.countDown();workers.shutdownNow(); }
    }

    @Test
    void chunkFiveSplitsTwentyQueriesWithoutLoss() throws Exception {
        AtomicInteger calls=new AtomicInteger();
        start(exchange->{
            JsonNode groups=mapper.readTree(exchange.getRequestBody()).path("groups");
            assertThat(groups.size()).isEqualTo(5);calls.incrementAndGet();
            List<Map<String,Object>> rows=new ArrayList<>();
            for(JsonNode group:groups) { rows.add(row(group,5)); }
            respond(exchange,Map.of("schema_version","joint-match.v1","results",rows));
        });
        properties.getJointMatcher().setBatchSize(5);
        List<JointMatchRequest> groups=new ArrayList<>();for(int i=0;i<20;i++) { groups.add(request("q"+i)); }
        assertThat(client().match(groups)).hasSize(20).allMatch(JointMatchOutcome::isNone);
        assertThat(calls.get()).isEqualTo(4);
    }

    @Test
    void sendsFiveProductsAndPreservesSixWayNone() throws Exception {
        AtomicReference<JsonNode> input = new AtomicReference<>();
        AtomicReference<String> upgrade = new AtomicReference<>();
        start(exchange -> {
            upgrade.set(exchange.getRequestHeaders().getFirst("Upgrade"));
            JsonNode body = mapper.readTree(exchange.getRequestBody()); input.set(body);
            respond(exchange, Map.of("schema_version", "joint-match.v1", "results", List.of(row(body.path("groups").get(0), 5))));
        });
        JointMatchOutcome outcome = client().match(List.of(request("q1"))).get(0);
        assertThat(outcome.isNone()).isTrue();
        assertThat(upgrade.get()).isNull();
        assertThat(outcome.getProbabilities()).hasSize(6);
        JsonNode group = input.get().path("groups").get(0);
        assertThat(group.path("query").path("name").asText()).isEqualTo("But bi");
        assertThat(group.path("candidates").get(0).path("unit").asText()).isEqualTo("cai");
        assertThat(group.path("candidates").get(1).path("unit").isNull()).isTrue();
        assertThat(group.path("candidates").get(0).has("code")).isFalse();
    }

    @Test
    void identityMismatchOnlyFailsItsOwnGroup() throws Exception {
        start(exchange -> {
            JsonNode groups = mapper.readTree(exchange.getRequestBody()).path("groups");
            Map<String, Object> invalid = row(groups.get(1), 1); invalid.put("checkpoint_sha256", "wrong-checkpoint");
            respond(exchange, Map.of("schema_version", "joint-match.v1", "results", List.of(invalid, row(groups.get(0), 2))));
        });
        List<JointMatchOutcome> outcomes = client().match(List.of(request("q1"), request("q2")));
        assertThat(outcomes.get(0).getSelectedIndex()).isEqualTo(2);
        assertThat(outcomes.get(1).getFailureReason()).isEqualTo("invalid_response");
    }

    @Test
    void duplicateQueryAndWrongCandidateOrderAreRejected() throws Exception {
        start(exchange -> {
            JsonNode group = mapper.readTree(exchange.getRequestBody()).path("groups").get(0);
            Map<String, Object> value = row(group, 0);
            value.put("candidate_ids", List.of("c1", "c0", "c2", "c3", "c4"));
            respond(exchange, Map.of("schema_version", "joint-match.v1", "results", List.of(value)));
        });
        assertThat(client().match(List.of(request("q1"))).get(0).isSuccess()).isFalse();
    }

    @Test
    void validatesProbabilityAgainstLogitsAndDecision() throws Exception {
        start(exchange -> {
            JsonNode group = mapper.readTree(exchange.getRequestBody()).path("groups").get(0);
            Map<String, Object> value = row(group, 0);
            value.put("probabilities", List.of(0.1, 0.1, 0.1, 0.1, 0.1, 0.5));
            respond(exchange, Map.of("schema_version", "joint-match.v1", "results", List.of(value)));
        });
        assertThat(client().match(List.of(request("q1"))).get(0).getFailureReason()).isEqualTo("invalid_response");
    }

    @Test
    void boundedChunksAndCircuitAvoidRepeatedFailedCalls() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        start(exchange -> { calls.incrementAndGet(); exchange.sendResponseHeaders(503, -1); exchange.close(); });
        properties.getJointMatcher().setBatchSize(1);
        properties.getJointMatcher().setCircuitMinimumCalls(1);
        List<JointMatchOutcome> outcomes = client().match(List.of(request("q1"), request("q2")));
        assertThat(calls.get()).isEqualTo(1);
        assertThat(outcomes.get(0).getFailureReason()).isEqualTo("http_503");
        assertThat(outcomes.get(1).getFailureReason()).isEqualTo("circuit_open");
    }

    @Test
    void deadlineBecomesFallbackWithoutUnboundedRetry() throws Exception {
        start(exchange -> {
            try { Thread.sleep(150); } catch (InterruptedException error) { Thread.currentThread().interrupt(); }
            exchange.close();
        });
        properties.getJointMatcher().setRequestTimeout(Duration.ofMillis(30));
        assertThat(client().match(List.of(request("q1"))).get(0).getFailureReason()).isEqualTo("timeout");
    }

    @Test
    void clientAdmissionQueueIsBoundedAndDoesNotSendRejectedGroups() throws Exception {
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        start(exchange -> {
            calls.incrementAndGet(); JsonNode group = mapper.readTree(exchange.getRequestBody()).path("groups").get(0);
            entered.countDown();
            try { release.await(3, java.util.concurrent.TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            respond(exchange, Map.of("schema_version", "joint-match.v1", "results", List.of(row(group, 5))));
        });
        properties.getJointMatcher().setQueueTimeout(Duration.ofMillis(20));
        PythonJointMatcherClient shared = client();
        java.util.concurrent.ExecutorService workers = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            java.util.concurrent.Future<List<JointMatchOutcome>> first = workers.submit(() -> shared.match(List.of(request("q1"))));
            assertThat(entered.await(2, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(shared.match(List.of(request("q2"))).get(0).getFailureReason()).isEqualTo("client_overloaded");
            assertThat(calls.get()).isEqualTo(1);
            release.countDown();assertThat(first.get(2, java.util.concurrent.TimeUnit.SECONDS).get(0).isNone()).isTrue();
        } finally { release.countDown();workers.shutdownNow(); }
    }

    @Test
    void interruptingALaterChunkPreservesAnEarlierNoneDecision() throws Exception {
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        start(exchange -> {
            JsonNode group = mapper.readTree(exchange.getRequestBody()).path("groups").get(0);
            if (calls.incrementAndGet() == 1) {
                respond(exchange, Map.of("schema_version", "joint-match.v1", "results", List.of(row(group, 5))));
            } else {
                entered.countDown();
                try { release.await(3, java.util.concurrent.TimeUnit.SECONDS); }
                catch (InterruptedException error) { Thread.currentThread().interrupt(); }
                exchange.close();
            }
        });
        properties.getJointMatcher().setBatchSize(1);
        PythonJointMatcherClient client = client();
        AtomicReference<List<JointMatchOutcome>> outcomes = new AtomicReference<>();
        Thread worker = new Thread(() -> outcomes.set(client.match(List.of(request("q1"), request("q2")))));
        worker.start();
        try {
            assertThat(entered.await(2, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            worker.interrupt(); worker.join(2000);
            assertThat(outcomes.get()).hasSize(2);
            assertThat(outcomes.get().get(0).isNone()).isTrue();
            assertThat(outcomes.get().get(1).getFailureReason()).isEqualTo("interrupted");
        } finally { release.countDown(); worker.interrupt(); worker.join(2000); }
    }

    private PythonJointMatcherClient client() {
        properties.getJointMatcher().setEndpoint("http://127.0.0.1:" + server.getAddress().getPort());
        return new PythonJointMatcherClient(properties, mapper, new SimpleMeterRegistry());
    }

    private JointMatchRequest request(String id) {
        List<MaterialSearchDocument> candidates = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            MaterialSearchDocument document = new MaterialSearchDocument(); document.setMaterialGoodsId("c" + i);
            document.setMaterialGoodsName("fabricated " + i); document.setMaterialGoodsCode("hidden-code");
            MaterialSearchUnit unit = new MaterialSearchUnit(); unit.setUnitName("cai"); unit.setMainUnit(i == 0);
            document.setUnits(List.of(unit)); candidates.add(document);
        }
        return new JointMatchRequest(id, "But bi", candidates);
    }

    private Map<String, Object> row(JsonNode group, int winner) {
        Map<String, Object> row = new LinkedHashMap<>();
        List<String> ids = new ArrayList<>(); for (JsonNode candidate : group.path("candidates")) { ids.add(candidate.path("id").asText()); }
        List<Double> scores = new ArrayList<>(), probabilities = new ArrayList<>();
        double denominator = Math.exp(4) + 5;
        for (int i = 0; i < 6; i++) { scores.add(i == winner ? 4d : 0d); probabilities.add(Math.exp(scores.get(i)) / denominator); }
        row.put("query_id", group.path("query_id").asText()); row.put("candidate_ids", ids);
        row.put("model_id", properties.getJointMatcher().getModelId());
        row.put("checkpoint_sha256", properties.getJointMatcher().getCheckpointSha256());
        row.put("logits", scores); row.put("probabilities", probabilities);
        row.put("raw_decision", winner == 5 ? "NONE" : "SELECT"); row.put("selected_index", winner == 5 ? null : winner);
        return row;
    }

    private void start(com.sun.net.httpserver.HttpHandler handler) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        httpWorkers=java.util.concurrent.Executors.newCachedThreadPool();server.setExecutor(httpWorkers);
        server.createContext("/v1/joint-match", handler); server.start();
    }

    private void respond(HttpExchange exchange, Object body) throws java.io.IOException {
        byte[] bytes = mapper.writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length); exchange.getResponseBody().write(bytes); exchange.close();
    }
}
