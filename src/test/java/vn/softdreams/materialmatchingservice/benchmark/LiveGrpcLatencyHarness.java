package vn.softdreams.materialmatchingservice.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.stub.MetadataUtils;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import vn.softdreams.grpc.materialmatching.MatchRequest;
import vn.softdreams.grpc.materialmatching.MatchResponse;
import vn.softdreams.grpc.materialmatching.MaterialMatchingServiceGrpc;

/** External client only: calls the running Engine, never builds a replacement pipeline. */
public final class LiveGrpcLatencyHarness implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path output;
    private final String company = required("live.companyId");
    private final String routing = required("live.routingKey");
    private final String runId = required("live.runId");
    private final int loadSeconds = Integer.parseInt(System.getProperty("live.loadSeconds", "180"));
    private final List<String> workload = new ArrayList<>();
    private final BufferedWriter requests;
    private final BufferedWriter cells;
    private final ManagedChannel channel;
    private final AtomicInteger sequence = new AtomicInteger();

    private LiveGrpcLatencyHarness() throws Exception {
        output = Paths.get(required("live.output"));
        for (JsonNode row : JSON.readTree(Paths.get(required("live.workload")).toFile())) {
            if (!company.equals(row.path("companyId").asText()) || !routing.equals(row.path("routingKey").asText())) {
                throw new IllegalArgumentException("Workload tenant/routing mismatch");
            }
            workload.add(row.path("queryText").asText());
        }
        if (workload.size() < 20 || workload.size() % 20 != 0 ||
            workload.stream().distinct().count() != workload.size() || workload.stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("Use distinct, nonempty queries in a workload divisible by 20");
        }
        Files.createDirectories(output);
        requests = Files.newBufferedWriter(output.resolve("requests.jsonl"), StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        cells = Files.newBufferedWriter(output.resolve("cells.jsonl"), StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        channel = NettyChannelBuilder.forAddress("127.0.0.1", 9095).usePlaintext().disableRetry().build();
        JSON.writerWithDefaultPrettyPrinter().writeValue(output.resolve("protocol.json").toFile(),
            Map.ofEntries(Map.entry("schemaVersion", "live-grpc-latency.v1"), Map.entry("startedAt", Instant.now().toString()),
                Map.entry("endpoint", "127.0.0.1:9095"), Map.entry("companyId", company), Map.entry("routingKey", routing),
                Map.entry("workloadQueries", workload.size()), Map.entry("rounds", 3), Map.entry("loadSeconds", loadSeconds),
                Map.entry("batchSizes", List.of(1, 5, 20)), Map.entry("loadConcurrency", List.of(1, 2, 4)),
                Map.entry("deadlineSeconds", 30), Map.entry("note", "Live gRPC Engine; warm-up excluded; no prediction cache")));
    }

    private static String required(String key) {
        String value = System.getProperty(key);
        if (value == null || value.isBlank()) { throw new IllegalArgumentException("Missing " + key); }
        return value;
    }

    private List<String> chunk(int offset, int batch) {
        List<String> result = new ArrayList<>();
        for (int i = 0; i < batch; i++) { result.add(workload.get((offset + i) % workload.size())); }
        return result;
    }

    private boolean request(String cell, String phase, int round, int batch, int concurrency, List<String> queries) throws IOException {
        String clientId = runId + "-" + sequence.incrementAndGet();
        MatchRequest input = MatchRequest.newBuilder().setCompanyId(company).setUserId(runId)
            .setSourceSystem("live-latency:" + runId).addAllDescriptions(queries).build();
        Metadata headers = new Metadata();
        headers.put(Metadata.Key.of("routing-key", Metadata.ASCII_STRING_MARSHALLER), routing);
        headers.put(Metadata.Key.of("x-latency-request-id", Metadata.ASCII_STRING_MARSHALLER), clientId);
        long epoch = System.currentTimeMillis(), began = System.nanoTime();
        String status = "OK", code = null;
        int returned = 0;
        List<Map<String, Object>> responseRows = new ArrayList<>();
        try {
            MatchResponse response = MaterialMatchingServiceGrpc.newBlockingStub(channel)
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers))
                .withDeadlineAfter(30, TimeUnit.SECONDS).match(input);
            returned = response.getResultsCount();
            if (returned != queries.size()) { status = "INVALID_RESPONSE_COUNT"; }
            for (String query : queries) {
                if (!response.containsResults(query)) { status = "INVALID_RESPONSE_KEYS"; continue; }
                vn.softdreams.grpc.materialmatching.InvoiceMatchingResult result = response.getResultsOrThrow(query);
                responseRows.add(Map.of("queryText", query, "status", result.getStatus(), "selectedId",
                    result.hasMatched() && result.getMatched().getRowsCount() > 0
                        ? result.getMatched().getRows(0).getMaterialGoodsId() : ""));
            }
        } catch (StatusRuntimeException error) { status = "GRPC_ERROR"; code = error.getStatus().getCode().name(); }
        double elapsed = (System.nanoTime() - began) / 1e6;
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("clientRequestId", clientId); row.put("cell", cell); row.put("phase", phase); row.put("round", round);
        row.put("batchSize", batch); row.put("concurrency", concurrency); row.put("startEpochMs", epoch);
        row.put("endEpochMs", System.currentTimeMillis()); row.put("totalMs", elapsed);
        row.put("status", status); row.put("grpcCode", code); row.put("queryCount", queries.size());
        row.put("returnedQueries", returned); row.put("queries", queries); row.put("response", responseRows);
        synchronized (requests) { requests.write(JSON.writeValueAsString(row)); requests.newLine(); requests.flush(); }
        return "OK".equals(status);
    }

    private void warmup(int batch, boolean initial) throws Exception {
        long began = System.nanoTime(); int count = 0;
        while (count < (initial ? 30 : 5) || (initial && System.nanoTime() - began < TimeUnit.SECONDS.toNanos(30))) {
            if (!request("warmup-b" + batch, "warmup", -1, batch, 1, chunk(count * batch, batch))) {
                throw new IllegalStateException("Warm-up gRPC failure; preserved without proceeding to measurement");
            }
            count++;
        }
    }

    private void cell(String phase, int batch, int concurrency, int round) throws Exception {
        warmup(batch, false);
        String cell = phase + "-b" + batch + "-c" + concurrency + "-r" + round;
        long epoch = System.currentTimeMillis(), began = System.nanoTime();
        long until = began + TimeUnit.SECONDS.toNanos(loadSeconds);
        AtomicInteger cursor = new AtomicInteger(), count = new AtomicInteger();
        ExecutorService workers = Executors.newFixedThreadPool(concurrency);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int worker = 0; worker < concurrency; worker++) {
                futures.add(workers.submit(() -> {
                    try {
                        while (true) {
                            if ("load".equals(phase) && System.nanoTime() >= until) { break; }
                            int offset = cursor.getAndAdd(batch);
                            if ("warm".equals(phase) && offset >= workload.size()) { break; }
                            request(cell, phase, round, batch, concurrency, chunk(offset, batch)); count.incrementAndGet();
                        }
                    } catch (IOException error) { throw new RuntimeException(error); }
                }));
            }
            workers.shutdown();
            for (Future<?> future : futures) { future.get(); }
        } finally { workers.shutdownNow(); }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("cell", cell); row.put("phase", phase); row.put("round", round); row.put("batchSize", batch);
        row.put("concurrency", concurrency); row.put("startEpochMs", epoch); row.put("endEpochMs", System.currentTimeMillis());
        row.put("wallSeconds", (System.nanoTime() - began) / 1e9); row.put("samples", count.get());
        row.put("issuanceSeconds", "load".equals(phase) ? loadSeconds : null);
        cells.write(JSON.writeValueAsString(row)); cells.newLine(); cells.flush(); System.out.println(JSON.writeValueAsString(row));
    }

    private void run() throws Exception {
        warmup(5, true);
        int[][] orders = {{1, 5, 20}, {5, 20, 1}, {20, 1, 5}};
        for (int round = 0; round < 3; round++) { for (int batch : orders[round]) { cell("warm", batch, 1, round); } }
        for (int concurrency : List.of(1, 2, 4)) { cell("load", 5, concurrency, 0); }
    }

    @Override public void close() throws Exception { channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS); requests.close(); cells.close(); }

    public static void main(String[] args) throws Exception {
        ((ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME))
            .setLevel(ch.qos.logback.classic.Level.WARN);
        try (LiveGrpcLatencyHarness harness = new LiveGrpcLatencyHarness()) { harness.run(); }
    }
}
