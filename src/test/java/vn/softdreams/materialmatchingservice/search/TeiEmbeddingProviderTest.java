package vn.softdreams.materialmatchingservice.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class TeiEmbeddingProviderTest {
    private HttpServer server;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @AfterEach
    void stopServer() {
        if (server != null) { server.stop(0); }
    }

    @Test
    void prefixesInputsAndParsesBatchResponse() throws Exception {
        AtomicReference<JsonNode> requestBody = new AtomicReference<>();
        start(exchange -> {
            requestBody.set(objectMapper.readTree(exchange.getRequestBody()));
            respond(exchange, 200, "[[1.0,0.0,0.0],[0.0,1.0,0.0]]");
        });
        TeiEmbeddingProvider provider = provider(3, 32);

        List<float[]> result = provider.embedQueries(Arrays.asList("  Bút bi xanh  ", null));

        assertThat(result).hasSize(2);
        assertThat(result.get(0)).containsExactly(1f, 0f, 0f);
        assertThat(requestBody.get().path("inputs").get(0).asText()).isEqualTo("query: Bút bi xanh");
        assertThat(requestBody.get().path("inputs").get(1).asText()).isEqualTo("query: ");
        assertThat(requestBody.get().path("truncate").asBoolean()).isTrue();
        assertThat(requestBody.get().path("normalize").asBoolean()).isTrue();
    }

    @Test
    void chunksRequestsAtConfiguredBatchSize() throws Exception {
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        start(exchange -> {
            calls.incrementAndGet();
            respond(exchange, 200, "[[1.0,0.0,0.0]]");
        });
        TeiEmbeddingProvider provider = provider(3, 1);

        provider.embedPassages(Arrays.asList("one", "two"));

        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void exposesRateLimitAsTransientFailure() throws Exception {
        start(exchange -> respond(exchange, 429, "{\"error\":\"busy\"}"));
        TeiEmbeddingProvider provider = provider(3, 32);

        assertThatThrownBy(() -> provider.embedQueries(Arrays.asList("Bút")))
            .isInstanceOfSatisfying(TeiEmbeddingException.class, error -> {
                assertThat(error.getStatusCode()).isEqualTo(429);
                assertThat(error.isTransientFailure()).isTrue();
            });
    }

    @Test
    void rejectsUnexpectedDimensionsAsNonTransientResponse() throws Exception {
        start(exchange -> respond(exchange, 200, "[[1.0,0.0]]"));
        TeiEmbeddingProvider provider = provider(3, 32);

        assertThatThrownBy(() -> provider.embedQueries(Arrays.asList("Bút")))
            .isInstanceOfSatisfying(TeiEmbeddingException.class, error -> {
                assertThat(error.getStatusCode()).isEqualTo(422);
                assertThat(error.isTransientFailure()).isFalse();
            });
    }

    private TeiEmbeddingProvider provider(int dimensions, int batchSize) {
        MaterialSearchProperties properties = new MaterialSearchProperties();
        properties.getEmbedding().setEndpoint("http://127.0.0.1:" + server.getAddress().getPort());
        properties.getEmbedding().setDimensions(dimensions);
        properties.getEmbedding().setBatchSize(batchSize);
        properties.getEmbedding().setConnectTimeout(Duration.ofSeconds(1));
        properties.getEmbedding().setRequestTimeout(Duration.ofSeconds(2));
        return new TeiEmbeddingProvider(properties, objectMapper, new SimpleMeterRegistry());
    }

    private void start(Handler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/embed", exchange -> handler.handle(exchange));
        server.start();
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @FunctionalInterface
    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }
}
