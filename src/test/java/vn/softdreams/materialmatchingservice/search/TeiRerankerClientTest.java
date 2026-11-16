package vn.softdreams.materialmatchingservice.search;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class TeiRerankerClientTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private HttpServer server;
    private TeiRerankerClient client;
    private ExecutorService serverExecutor;

    @AfterEach
    void close() {
        if (client != null) { client.close(); }
        if (server != null) { server.stop(0); }
        if (serverExecutor != null) { serverExecutor.shutdownNow(); }
    }

    @Test
    void sendsExpectedContractAndRestoresScoresByIndex() throws Exception {
        AtomicReference<JsonNode> body = new AtomicReference<>();
        start(exchange -> { body.set(mapper.readTree(exchange.getRequestBody())); respond(exchange, 200,
            "[{\"index\":1,\"score\":0.2},{\"index\":0,\"score\":0.9}]"); });

        RerankOutcome result = client().rerank(Collections.singletonList(
            new RerankRequest("B\u00fat bi xanh", Arrays.asList("B\u00fat bi", "V\u1edf")))).get(0);

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getScores()).containsExactly(0.9d, 0.2d);
        assertThat(body.get().path("raw_scores").asBoolean()).isFalse();
        assertThat(body.get().path("return_text").asBoolean()).isFalse();
        assertThat(body.get().path("truncate").asBoolean()).isTrue();
    }

    @Test
    void rejectsDuplicateMissingAndNonFiniteResults() throws Exception {
        start(exchange -> respond(exchange, 200,
            "[{\"index\":0,\"score\":0.9},{\"index\":0,\"score\":0.2}]") );

        RerankOutcome result = client().rerank(Collections.singletonList(
            new RerankRequest("query", Arrays.asList("one", "two")))).get(0);

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getFailureReason()).isEqualTo("invalid_response");
    }

    @Test
    void oneFailedQueryDoesNotAffectAnother() throws Exception {
        start(exchange -> {
            JsonNode body = mapper.readTree(exchange.getRequestBody());
            if (body.path("query").asText().equals("bad")) { respond(exchange, 429, "{}"); }
            else { respond(exchange, 200, "[{\"index\":0,\"score\":0.8}]"); }
        });

        List<RerankOutcome> results = client().rerank(Arrays.asList(
            new RerankRequest("bad", Collections.singletonList("one")),
            new RerankRequest("good", Collections.singletonList("two"))));

        assertThat(results.get(0).isSuccess()).isFalse();
        assertThat(results.get(0).getFailureReason()).isEqualTo("http_429");
        assertThat(results.get(1).isSuccess()).isTrue();
    }

    @Test
    void timeoutAndServerErrorBecomePerQueryFallbacks() throws Exception {
        start(exchange -> {
            JsonNode body = mapper.readTree(exchange.getRequestBody());
            if (body.path("query").asText().equals("slow")) {
                try { Thread.sleep(200); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                respond(exchange, 200, "[{\"index\":0,\"score\":0.8}]");
            } else { respond(exchange, 503, "{}"); }
        });
        TeiRerankerClient value = client(Duration.ofMillis(50));

        List<RerankOutcome> results = value.rerank(Arrays.asList(
            new RerankRequest("slow", Collections.singletonList("one")),
            new RerankRequest("server", Collections.singletonList("two"))));

        assertThat(results).allMatch(result -> !result.isSuccess());
        assertThat(results.get(1).getFailureReason()).isEqualTo("http_503");
    }

    @Test
    void opensCircuitAfterRepeatedTransientFailures() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        start(exchange -> { calls.incrementAndGet(); respond(exchange, 503, "{}"); });
        MaterialSearchProperties properties = new MaterialSearchProperties();
        properties.getReranker().setConcurrency(4);
        properties.getReranker().setEndpoint("http://127.0.0.1:" + server.getAddress().getPort());
        properties.getReranker().setCircuitMinimumCalls(10);
        properties.getReranker().setCircuitFailureRateThreshold(0.5d);
        client = new TeiRerankerClient(properties, mapper, new SimpleMeterRegistry());

        for (int i = 0; i < 10; i++) {
            assertThat(client.rerank(Collections.singletonList(
                new RerankRequest("query", Collections.singletonList("text")))).get(0).isSuccess()).isFalse();
        }
        RerankOutcome rejected = client.rerank(Collections.singletonList(
            new RerankRequest("query", Collections.singletonList("text")))).get(0);

        assertThat(rejected.getFailureReason()).isEqualTo("circuit_open");
        assertThat(calls).hasValue(10);
    }

    private TeiRerankerClient client() { return client(Duration.ofSeconds(2)); }
    private TeiRerankerClient client(Duration timeout) {
        MaterialSearchProperties properties = new MaterialSearchProperties();
        properties.getReranker().setConcurrency(4);
        properties.getReranker().setEndpoint("http://127.0.0.1:" + server.getAddress().getPort());
        properties.getReranker().setRequestTimeout(timeout); properties.getReranker().setConnectTimeout(Duration.ofSeconds(1));
        client = new TeiRerankerClient(properties, mapper, new SimpleMeterRegistry()); return client;
    }

    private void start(Handler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        serverExecutor = Executors.newCachedThreadPool();
        server.setExecutor(serverExecutor);
        server.createContext("/rerank", exchange -> handler.handle(exchange)); server.start();
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8); exchange.sendResponseHeaders(status, bytes.length);
        try { exchange.getResponseBody().write(bytes); } catch (IOException ignored) {} finally { exchange.close(); }
    }

    @FunctionalInterface private interface Handler { void handle(HttpExchange exchange) throws IOException; }
}
