package vn.softdreams.materialmatchingservice.benchmark;

import com.fasterxml.jackson.databind.*;
import io.grpc.*;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.MetadataUtils;
import io.micrometer.core.instrument.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.apache.http.HttpHost;
import org.elasticsearch.client.*;
import org.springframework.test.util.ReflectionTestUtils;
import vn.softdreams.grpc.materialmatching.*;
import vn.softdreams.materialmatchingservice.cdc.CdcNormalizerProperties;
import vn.softdreams.materialmatchingservice.grpc.*;
import vn.softdreams.materialmatchingservice.habit.*;
import vn.softdreams.materialmatchingservice.query.*;
import vn.softdreams.materialmatchingservice.repository.*;
import vn.softdreams.materialmatchingservice.retrieval.CandidateUnionService;
import vn.softdreams.materialmatchingservice.search.*;
import vn.softdreams.materialmatchingservice.search.evaluation.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** Opt-in real TCP gRPC benchmark. Never loaded by Spring or normal tests. */
public final class GrpcLatencyHarness implements AutoCloseable {
    static final ObjectMapper JSON = new ObjectMapper();
    static final UUID COMPANY = UUID.fromString("00000000-0000-0000-0000-000000000001");
    static final Metadata.Key<String> REQUEST_ID = Metadata.Key.of("benchmark-request-id", Metadata.ASCII_STRING_MARSHALLER);
    static final ConcurrentMap<String, Trace> TRACES = new ConcurrentHashMap<>();
    final Path output;
    final MaterialSearchProperties properties;
    final TraceMeters meters = new TraceMeters();
    final RestClient es;
    final LocalOnnxEmbeddingProvider embeddings;
    final ElasticsearchMaterialStore store;
    final HybridMaterialSearchService baseline;
    final QueryProcessor processor;
    final List<Query> test = new ArrayList<>(), dev = new ArrayList<>();
    final Map<String, Server> servers = new LinkedHashMap<>();
    final Map<String, ManagedChannel> channels = new LinkedHashMap<>();
    final BufferedWriter requests, cells;
    final AtomicLong sequence = new AtomicLong();
    final JsonNode trial;
    volatile PythonJointMatcherClient joint;

    static class Query {
        final String id, name, suite;
        Query(String id, String name, String suite) { this.id = id; this.name = name; this.suite = suite; }
    }
    static class Trace {
        final List<Map<String,Object>> events = new CopyOnWriteArrayList<>();
        void add(String stage, Map<String,Object> fields) {
            Map<String,Object> row = new LinkedHashMap<>(fields); row.put("stage", stage); events.add(row);
        }
    }
    /** Capture degraded retrieval even when the public RPC succeeds. */
    static class TraceMeters extends SimpleMeterRegistry {
        @Override protected Counter newCounter(Meter.Id id) {
            Counter delegate = super.newCounter(id);
            return new Counter() {
                public Meter.Id getId() { return delegate.getId(); }
                public double count() { return delegate.count(); }
                public void increment(double amount) {
                    delegate.increment(amount);
                    if (id.getName().contains("fallback")) {
                        MatchingTrace.event("fallback", Map.of("component", id.getName(), "reason",
                            String.valueOf(id.getTag("reason")), "count", amount));
                    }
                }
            };
        }
    }

    GrpcLatencyHarness(Path output) throws Exception {
        this.output = output; Files.createDirectories(output);
        trial = System.getProperty("latency.config") == null ? JSON.createObjectNode() :
            JSON.readTree(Paths.get(System.getProperty("latency.config")).toFile());
        requests = Files.newBufferedWriter(output.resolve("requests.jsonl"), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        cells = Files.newBufferedWriter(output.resolve("cells.jsonl"), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        ElasticsearchHybridBenchmarkTest fixture = new ElasticsearchHybridBenchmarkTest();
        ReflectionTestUtils.setField(fixture, "metrics", meters);
        properties = fixture.properties(System.getProperty("latency.es", "http://127.0.0.1:19200"), System.getProperty("latency.index"));
        if (!properties.getPhysicalIndex().startsWith("material-goods-benchmark-latency-")) {
            throw new IllegalArgumentException("Isolated latency index required");
        }
        properties.getAttributes().setEnabled(true);
        properties.getReranker().setEnabled(false);
        properties.getJointMatcher().setEnabled(true);
        properties.getJointMatcher().setEndpoint(System.getProperty("latency.joint", "http://127.0.0.1:18095"));
        properties.getJointMatcher().setConcurrency(trial.path("java_joint").path("concurrency").asInt(1));
        properties.getJointMatcher().setBatchSize(trial.path("java_joint").path("chunk").asInt(4));
        properties.getJointMatcher().setQueueTimeout(Duration.ofMillis(100));
        properties.getJointMatcher().setRequestTimeout(Duration.ofSeconds(10));
        write(output.resolve("effective-java-config.json"), Map.of("chunk", properties.getJointMatcher().getBatchSize(),
            "concurrency", properties.getJointMatcher().getConcurrency(), "queue_timeout_ms", 100, "budget_ms", 10000));
        properties.getEmbedding().setIntraOpThreads(6);
        properties.getEmbedding().setConcurrency(1);
        es = RestClient.builder(HttpHost.create(properties.getEndpoint())).build();
        store = new ElasticsearchMaterialStore(es, JSON, properties, meters);
        long load = System.nanoTime();
        embeddings = new LocalOnnxEmbeddingProvider(properties, meters);
        write(output.resolve("java-model-load.json"), Map.of("ms", elapsed(load)));
        baseline = spy(fixture.searchService(properties, store, embeddings, null));
        doAnswer(call -> {
            long began = System.nanoTime();
            @SuppressWarnings("unchecked") List<List<HybridMaterialCandidate>> rows = (List<List<HybridMaterialCandidate>>) call.callRealMethod();
            MatchingTrace.event("retrieval", Map.of("ms", elapsed(began)));
            List<List<String>> ids = new ArrayList<>();
            int eligible = 0;
            for (List<HybridMaterialCandidate> row : rows) {
                List<String> group = new ArrayList<>();
                for (HybridMaterialCandidate c : row) { group.add(c.getDocument().getMaterialGoodsId()); }
                ids.add(group); if (row.size() == 5) { eligible++; }
            }
            MatchingTrace.event("shortlists", Map.of("ids", ids, "eligible", eligible, "queries", rows.size()));
            return rows;
        }).when(baseline).search(any(), anyString(), anyList());
        processor = fixture.queryProcessor(Collections.emptyList());
        for (JsonNode g : JSON.readTree(Paths.get(System.getProperty("latency.groups")).toFile())) {
            Query q = new Query(g.path("query_id").asText(), g.path("query").path("name").asText(), g.path("suite").asText());
            ("dev".equals(q.suite) ? dev : test).add(q);
        }
        if (test.size() != 740 || dev.size() != 1130 || test.stream().map(q -> q.name).distinct().count() != 740) {
            throw new IllegalArgumentException("Unexpected workload or duplicate test descriptions");
        }
        Collections.shuffle(test, new Random(20261214)); Collections.shuffle(dev, new Random(20261215));
        List<Map<String,Object>> schedule = new ArrayList<>();
        for (Query q : test) { schedule.add(Map.of("id", q.id, "suite", q.suite, "name", q.name)); }
        write(output.resolve("schedule.json"), schedule);
        resetJoint();
    }

    void resetJoint() { joint = new PythonJointMatcherClient(properties, JSON, meters); }

    void prepare() throws Exception {
        store.ensureInitialIndex();
        JsonNode catalog = JSON.readTree(Paths.get(System.getProperty("latency.catalog")).toFile());
        if (catalog.size() != 7679) { throw new IllegalArgumentException("Expected 7679 catalog rows"); }
        Set<String> seen = new HashSet<>(); QueryNormalizer normalizer = new QueryNormalizer();
        List<MaterialSearchDocument> docs = new ArrayList<>(); List<String> texts = new ArrayList<>();
        for (JsonNode row : catalog) {
            MaterialSearchDocument d = new MaterialSearchDocument();
            d.setMaterialGoodsId(row.path("id").asText());
            if (!seen.add(d.getMaterialGoodsId())) { throw new IllegalArgumentException("Duplicate catalog ID"); }
            d.setSourceId("benchmark"); d.setDatabase("BENCHMARK"); d.setCompanyId(COMPANY.toString());
            d.setDocumentId(MaterialSearchDocument.documentId("benchmark", COMPANY.toString(), d.getMaterialGoodsId()));
            d.setActive(true); d.setTombstone(false);
            d.setMaterialGoodsCode(row.path("materialGoodsCode").asText("")); d.setMaterialGoodsName(row.path("materialGoodsName").asText());
            d.setNormalizedCode(normalizer.toLexicalKey(d.getMaterialGoodsCode())); d.setNormalizedName(normalizer.toLexicalKey(d.getMaterialGoodsName()));
            String unit = row.path("unitName").asText("");
            d.setSearchText(d.getMaterialGoodsCode() + " | " + d.getMaterialGoodsName() + " | " + unit);
            d.setSemanticText((d.getMaterialGoodsName() + " | " + d.getMaterialGoodsCode() + " | " + unit).toLowerCase(Locale.ROOT));
            if (!unit.isEmpty()) { MaterialSearchUnit u = new MaterialSearchUnit(); u.setUnitName(unit); u.setMainUnit(true); d.setUnits(List.of(u)); }
            docs.add(d); texts.add(d.getSemanticText());
        }
        // Indexing and vector creation are outside all request clocks.
        List<float[]> vectors = embeddings.embedPassages(texts);
        List<ElasticsearchMaterialStore.VersionedDocument> chunk = new ArrayList<>();
        for (int i=0;i<docs.size();i++) {
            docs.get(i).setEmbedding(vectors.get(i)); docs.get(i).setEmbeddingModelId(embeddings.modelId());
            chunk.add(new ElasticsearchMaterialStore.VersionedDocument(docs.get(i), 1L));
            if (chunk.size()==100 || i==docs.size()-1) { store.bulkUpsert(chunk); chunk.clear(); }
        }
        es.performRequest(new Request("POST", "/" + properties.getPhysicalIndex() + "/_refresh")); store.activateReadAlias();
        write(output.resolve("index-ready.json"), Map.of("index", properties.getPhysicalIndex(), "catalog", docs.size()));
    }

    /** Same baseline Top-5 in both arms. Only this test adapter bypasses serving gates. */
    List<AdaptiveQueryResult> allJoint(UUID company, String routing, List<QueryFeatures> features) {
        List<List<HybridMaterialCandidate>> pools = baseline.search(company, routing, features);
        return selectAllJoint(pools, features, joint);
    }

    static List<AdaptiveQueryResult> selectAllJoint(List<List<HybridMaterialCandidate>> pools, List<QueryFeatures> features, JointMatcherClient joint) {
        if(pools.size()!=features.size()) { throw new IllegalArgumentException("Feature/pool count mismatch"); }
        List<JointMatchRequest> input = new ArrayList<>(); List<Integer> indexes = new ArrayList<>();
        List<AdaptiveQueryResult> result = new ArrayList<>();
        for (int i=0;i<pools.size();i++) {
            List<HybridMaterialCandidate> pool = pools.get(i);
            result.add(new AdaptiveQueryResult(pool.isEmpty() ? AdaptiveQueryResult.Decision.NO_CANDIDATES :
                AdaptiveQueryResult.Decision.BASELINE_SELECTED, pool, "insufficient_candidates", "benchmark-all-five.v1", Map.of(), null));
            if (pool.size()==5) {
                if(pool.stream().map(c->c.getDocument().getMaterialGoodsId()).distinct().count()!=5) {
                    throw new IllegalArgumentException("Duplicate candidate ID");
                }
                List<MaterialSearchDocument> docs = new ArrayList<>(); for (HybridMaterialCandidate c : pool) { docs.add(c.getDocument()); }
                input.add(new JointMatchRequest("q"+i, features.get(i).getOriginalText(), docs)); indexes.add(i);
            }
        }
        MatchingTrace.event("joint_requested", Map.of("groups", input.size()));
        List<JointMatchOutcome> outcomes = input.isEmpty() ? List.of() : joint.match(input);
        if (outcomes.size()!=input.size()) { throw new IllegalStateException("Invalid outcome count"); }
        int completed=0;
        List<Map<String,Object>> decisions=new ArrayList<>();
        for (int j=0;j<input.size();j++) {
            int i=indexes.get(j); JointMatchOutcome o=outcomes.get(j);
            List<HybridMaterialCandidate> pool = new ArrayList<>(pools.get(i));
            AdaptiveQueryResult.Decision decision;
            if (!o.isSuccess()) {
                decision=AdaptiveQueryResult.Decision.MODEL_UNAVAILABLE;
                MatchingTrace.event("inference_failure", Map.of("reason", o.getFailureReason(), "query_index", i));
            } else {
                completed++;
                decision=o.isNone()?AdaptiveQueryResult.Decision.MODEL_NONE:AdaptiveQueryResult.Decision.MODEL_SELECTED;
                if (!o.isNone()) { HybridMaterialCandidate selected=pool.remove(o.getSelectedIndex()); pool.add(0,selected); }
            }
            result.set(i,new AdaptiveQueryResult(decision,pool,o.isSuccess()?"model_completed":o.getFailureReason(),
                "benchmark-all-five.v1",Map.of(),o.isSuccess()?o.getProbabilities().get(5):null).withJointOutcome(o));
            Map<String,Object> recorded=new LinkedHashMap<>();
            recorded.put("query_index",i);recorded.put("success",o.isSuccess());
            recorded.put("decision",o.isSuccess()?(o.isNone()?"NONE":input.get(j).getCandidates().get(o.getSelectedIndex()).getMaterialGoodsId()):null);
            recorded.put("failure",o.getFailureReason());decisions.add(recorded);
        }
        MatchingTrace.event("inference_completed", Map.of("groups", completed));
        MatchingTrace.event("joint_decisions",Map.of("decisions",decisions));
        return result;
    }

    void startServers() throws Exception {
        if (!store.isReadAliasReady()) { throw new IllegalStateException("Index not prepared"); }
        CdcNormalizerProperties cdc = new CdcNormalizerProperties(); CdcNormalizerProperties.Source source = new CdcNormalizerProperties.Source();
        source.setDatabase("BENCHMARK"); source.setRoutingKey("benchmark"); cdc.setSources(Map.of("benchmark",source));
        CdcSourceRegistry registry = new CdcSourceRegistry(cdc);
        for (String config : List.of("baseline","mmbert")) {
            MaterialSearchProperties serving = new MaterialSearchProperties();
            serving.setMode("baseline".equals(config)?MaterialSearchProperties.Mode.HYBRID:MaterialSearchProperties.Mode.ADAPTIVE);
            MaterialMatchingGrpcServiceImpl service = new MaterialMatchingGrpcServiceImpl();
            ReflectionTestUtils.setField(service,"searchProperties",serving);
            ReflectionTestUtils.setField(service,"queryProcessor",processor);
            ReflectionTestUtils.setField(service,"hybridSearchService",baseline);
            AdaptiveMaterialSearchService adaptive=mock(AdaptiveMaterialSearchService.class,withSettings().stubOnly());
            when(adaptive.search(any(),anyString(),anyList())).thenAnswer(call->allJoint(call.getArgument(0),call.getArgument(1),call.getArgument(2)));
            ReflectionTestUtils.setField(service,"adaptiveSearchService",adaptive);
            ReflectionTestUtils.setField(service,"sourceRegistry",registry);
            OnlineEvaluationService evaluation=mock(OnlineEvaluationService.class,withSettings().stubOnly());
            when(evaluation.assign(any(),any(),any())).thenReturn(OnlineEvaluationAssignment.ineligible());
            ReflectionTestUtils.setField(service,"onlineEvaluationService",evaluation);
            ReflectionTestUtils.setField(service,"habitProperties",new HabitProperties());
            HabitRankingService habit=mock(HabitRankingService.class,withSettings().stubOnly());
            when(habit.apply(any(),anyString(),any(),any(),any(),anyBoolean())).thenAnswer(call->call.getArgument(3));
            ReflectionTestUtils.setField(service,"habitRankingService",habit);
            MaterialGoodsCandidateRepository sql=mock(MaterialGoodsCandidateRepository.class, invocation->{
                MatchingTrace.event("fallback",Map.of("reason","unexpected_sql","method",invocation.getMethod().getName()));
                throw new IllegalStateException("SQL/legacy forbidden in benchmark");
            });
            ReflectionTestUtils.setField(service,"materialGoodsCandidateRepository",sql);
            ReflectionTestUtils.setField(service,"mappingHistoryRepository",mock(MaterialGoodsMappingHistoryRepository.class));
            ReflectionTestUtils.setField(service,"candidateUnionService",mock(CandidateUnionService.class));
            ServerInterceptor observer=new ServerInterceptor() {
                public <Q,R> ServerCall.Listener<Q> interceptCall(ServerCall<Q,R> call,Metadata headers,ServerCallHandler<Q,R> next) {
                    Trace trace=TRACES.get(headers.get(REQUEST_ID));
                    if(trace==null) { return next.startCall(call,headers); }
                    return Contexts.interceptCall(Context.current().withValue(MatchingTrace.OBSERVER,trace::add),call,headers,next);
                }
            };
            Server server=NettyServerBuilder.forAddress(new InetSocketAddress("127.0.0.1",0))
                .addService(ServerInterceptors.intercept(service,new GrpcRoutingInterceptor(),observer)).build().start();
            servers.put(config,server);
            channels.put(config,NettyChannelBuilder.forAddress("127.0.0.1",server.getPort()).usePlaintext().build());
        }
    }

    Map<String,Object> request(String config,String cell,String phase,int batch,int concurrency,List<Query> queries) throws Exception {
        String id=System.getProperty("latency.runId",output.getFileName().toString())+"-"+sequence.incrementAndGet(); Trace trace=new Trace(); TRACES.put(id,trace);
        Metadata meta=new Metadata(); meta.put(REQUEST_ID,id); meta.put(Metadata.Key.of("routing-key",Metadata.ASCII_STRING_MARSHALLER),"benchmark");
        MatchRequest.Builder input=MatchRequest.newBuilder().setCompanyId(COMPANY.toString()).setUserId("benchmark").setSourceSystem("benchmark");
        List<String> qids=new ArrayList<>(); for(Query q:queries) { input.addDescriptions(q.name);qids.add(q.id); }
        String status="OK";int returned=0;List<Map<String,Object>> responseRows=new ArrayList<>();
        long epoch=System.currentTimeMillis(),started=System.nanoTime();
        try {
            MatchResponse response=MaterialMatchingServiceGrpc.newBlockingStub(channels.get(config))
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(meta)).withDeadlineAfter(30,TimeUnit.SECONDS).match(input.build());
            returned=response.getResultsCount();
            if(returned!=queries.stream().map(q->q.name).distinct().count()) { status="INVALID_RESPONSE_COUNT"; }
            for(Query q:queries) {
                InvoiceMatchingResult value=response.getResultsMap().get(q.name);
                if(value!=null) { responseRows.add(Map.of("query_id",q.id,"status",value.getStatus(),"selected_id",
                    value.hasMatched() && value.getMatched().getRowsCount()>0?value.getMatched().getRows(0).getMaterialGoodsId():"")); }
            }
        } catch(StatusRuntimeException error) { status=error.getStatus().getCode().name(); }
        double ms=elapsed(started); TRACES.remove(id);
        Map<String,Object> row=new LinkedHashMap<>();
        row.put("run_id",System.getProperty("latency.runId",output.getFileName().toString()));
        row.put("request_id",id);row.put("cell",cell);row.put("phase",phase);row.put("config",config);row.put("batch_size",batch);
        row.put("concurrency",concurrency);row.put("start_epoch_ms",epoch);row.put("total_ms",ms);row.put("status",status);
        row.put("query_ids",qids);row.put("query_count",queries.size());row.put("returned_queries",returned);row.put("events",trace.events);
        row.put("unique_query_count",queries.stream().map(q->q.name).distinct().count());
        row.put("response",responseRows);
        synchronized(requests) { requests.write(JSON.writeValueAsString(row));requests.newLine();requests.flush(); }
        return row;
    }

    List<Query> chunk(List<Query> source,int offset,int batch) { return source.subList(offset,Math.min(source.size(),offset+batch)); }
    void warm(String config,int batch,boolean full) throws Exception {
        long began=System.nanoTime();int count=0;
        while(count<(full?30:5) || (full && elapsed(began)<30000)) {
            int offset=(count*batch)% (dev.size()-batch+1);
            Map<String,Object> row=request(config,"warmup-"+config+"-"+batch,"warmup",batch,1,chunk(dev,offset,batch));
            if(!"OK".equals(row.get("status"))) { throw new IllegalStateException("Warmup failed: "+row.get("status")); }
            count++;
        }
    }
    void cell(String config,String phase,int batch,int concurrency,int round,double seconds) throws Exception {
        resetJoint(); // synchronous requests have drained; new breaker and client semaphore for every cell
        List<Query> workload="dev".equals(trial.path("workload").asText())?dev:test;
        String cell=phase+"-"+config+"-b"+batch+"-c"+concurrency+"-r"+round;
        long epoch=System.currentTimeMillis(),began=System.nanoTime();AtomicInteger cursor=new AtomicInteger();
        List<Future<?>> jobs=new ArrayList<>(); ExecutorService workers=Executors.newFixedThreadPool(concurrency);
        long until=began+(long)(seconds*1e9);
        for(int worker=0;worker<concurrency;worker++) {
            jobs.add(workers.submit(()->{
                try {
                    while(true) {
                        if("load".equals(phase) && System.nanoTime()>=until) { break; }
                        int offset=cursor.getAndAdd(batch);
                        if("warm".equals(phase) && offset>=workload.size()) { break; }
                        offset=offset%workload.size();
                        request(config,cell,phase,batch,concurrency,chunk(workload,offset,batch));
                    }
                } catch(Exception error) { throw new RuntimeException(error); }
            }));
        }
        workers.shutdown();for(Future<?> job:jobs) { job.get(); }
        Map<String,Object> row=Map.of("cell",cell,"config",config,"phase",phase,"batch_size",batch,"concurrency",concurrency,
            "round",round,"start_epoch_ms",epoch,"wall_seconds",elapsed(began)/1000,"issuance_seconds",seconds);
        cells.write(JSON.writeValueAsString(row));cells.newLine();cells.flush();
        write(output.resolve("progress.json"),row);System.out.println(JSON.writeValueAsString(row));
    }

    void configuredLoad() throws Exception {
        startServers();warm("mmbert",5,true);
        int rounds=trial.path("rounds").asInt(1);
        for(int round=0;round<rounds;round++) {
            for(JsonNode c:trial.path("load_concurrency")) {
                warm("mmbert",5,false);
                cell("mmbert","load",5,c.asInt(),round,trial.path("load_seconds").asDouble(60));
            }
        }
        write(output.resolve("measurement-complete.json"),Map.of("completed",true,"epoch_ms",System.currentTimeMillis()));
    }

    void identity() throws Exception {
        startServers();warm("mmbert",5,true);resetJoint();
        for(int offset=0;offset<test.size();offset+=5) {
            request("mmbert","identity","identity",5,1,chunk(test,offset,5));
        }
        write(output.resolve("identity-complete.json"),Map.of("completed",true));
    }

    void measure(boolean smoke) throws Exception {
        startServers();
        if(smoke) {
            for(String config:channels.keySet()) {
                request(config,"smoke","smoke",5,1,chunk(dev,0,5));
                request(config,"smoke-duplicates","smoke",4,1,List.of(dev.get(0),dev.get(1),dev.get(0),dev.get(1)));
            }
            return;
        }
        for(String config:channels.keySet()) { warm(config,1,true); }
        for(int round=0;round<3;round++) {
            List<String> order=round%2==0?List.of("baseline","mmbert"):List.of("mmbert","baseline");
            for(int batch:List.of(1,5,20)) {
                for(String config:order) { warm(config,batch,false);cell(config,"warm",batch,1,round,0); }
            }
        }
        for(int concurrency:List.of(1,2,4)) {
            List<String> order=concurrency==2?List.of("mmbert","baseline"):List.of("baseline","mmbert");
            for(String config:order) { warm(config,5,false);cell(config,"load",5,concurrency,0,180); }
        }
        write(output.resolve("measurement-complete.json"),Map.of("completed",true,"epoch_ms",System.currentTimeMillis()));
    }
    static double elapsed(long started) { return (System.nanoTime()-started)/1e6; }
    static void write(Path path,Object value) throws IOException { JSON.writerWithDefaultPrettyPrinter().writeValue(path.toFile(),value); }
    public void close() throws Exception {
        for(ManagedChannel c:channels.values()) { c.shutdownNow().awaitTermination(5,TimeUnit.SECONDS); }
        for(Server s:servers.values()) { s.shutdownNow().awaitTermination(5,TimeUnit.SECONDS); }
        requests.close();cells.close();embeddings.close();es.close();meters.close();
    }
    public static void main(String[] args) throws Exception {
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        Path out=Paths.get(System.getProperty("latency.output")).toAbsolutePath();long start=System.nanoTime();
        try(GrpcLatencyHarness harness=new GrpcLatencyHarness(out)) {
            if("prepare".equals(args[0])) { harness.prepare(); }
            else if("configured-load".equals(args[0])) { harness.configuredLoad(); }
            else if("identity".equals(args[0])) { harness.identity(); }
            else if("diagnose".equals(args[0])) {
                harness.startServers();
                for(String config:harness.channels.keySet()) { harness.warm(config,20,false); }
                for(String offset:System.getProperty("latency.diagnosticOffsets","0").split(",")) {
                    harness.request("mmbert","diagnostic-b20-"+offset,"diagnostic",20,1,harness.chunk(harness.test,Integer.parseInt(offset),20));
                }
            }
            else if("startup".equals(args[0])) {
                harness.startServers();long warmed=System.nanoTime();
                for(String config:harness.channels.keySet()) { harness.request(config,"startup","warmup",5,1,harness.chunk(harness.dev,0,5)); }
                write(out.resolve("java-ready.json"),Map.of("ready_ms",elapsed(start),"warmup_ms",elapsed(warmed),"epoch_ms",System.currentTimeMillis()));
            } else { harness.measure("smoke".equals(args[0])); }
        }
    }
}
