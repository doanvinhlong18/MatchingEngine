package vn.softdreams.materialmatchingservice.search;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "material-matching.search.reindex", name = "enabled", havingValue = "true")
public class FullReindexCoordinator {
    private static final Logger log = LoggerFactory.getLogger(FullReindexCoordinator.class);
    private final MaterialSearchProperties properties;
    private final CdcSourceRegistry sourceRegistry;
    private final MaterialSearchAggregateRepository repository;
    private final EmbeddingProvider embeddingProvider;
    private final ElasticsearchMaterialStore store;
    private final ObjectMapper objectMapper;
    private final MeterRegistry meterRegistry;

    public FullReindexCoordinator(MaterialSearchProperties properties, CdcSourceRegistry sourceRegistry,
        MaterialSearchAggregateRepository repository, EmbeddingProvider embeddingProvider,
        ElasticsearchMaterialStore store, ObjectMapper objectMapper, MeterRegistry meterRegistry) {
        this.properties = properties;
        this.sourceRegistry = sourceRegistry;
        this.repository = repository;
        this.embeddingProvider = embeddingProvider;
        this.store = store;
        this.objectMapper = objectMapper;
        this.meterRegistry = meterRegistry;
    }

    public ReindexReport execute() {
        long startedAt = System.currentTimeMillis();
        store.ensureInitialIndex();
        Map<String, Long> l0 = captureEndOffsets();
        long indexed = 0L;
        Map<String, Long> sourceCounts = new LinkedHashMap<>();
        for (CdcSourceRegistry.Source source : sourceRegistry.all()) {
            long count = scanSource(source);
            sourceCounts.put(source.getSourceId(), count);
            indexed += count;
        }
        Map<String, Long> l1 = captureEndOffsets();
        waitForBarrier(l1);
        long activeCount = store.countActive();
        if (activeCount <= 0L && indexed > 0L) { throw new IllegalStateException("Reindex validation failed: no active Elasticsearch document"); }
        for (Map.Entry<String, Long> sourceCount : sourceCounts.entrySet()) {
            if (sourceCount.getValue() > 0L && store.countActive(sourceCount.getKey()) <= 0L) {
                throw new IllegalStateException("Reindex validation failed: source missing from index " + sourceCount.getKey());
            }
        }
        store.activateReadAlias();
        ReindexReport report = new ReindexReport(properties.getPhysicalIndex(), startedAt, System.currentTimeMillis(),
            l0, l1, sourceCounts, indexed, activeCount, "READY");
        persist(report);
        meterRegistry.counter("material_matching.search.reindex", "outcome", "ready").increment();
        return report;
    }

    private long scanSource(CdcSourceRegistry.Source source) {
        UUID lastId = null;
        long indexed = 0L;
        while (true) {
            List<MaterialSearchAggregateRepository.MaterialIdentity> page = repository.findActivePage(source, lastId,
                properties.getReindex().getPageSize());
            if (page.isEmpty()) { return indexed; }
            List<MaterialSearchDocument> documents = new ArrayList<>(page.size());
            Map<String, Object> snapshotPosition = new LinkedHashMap<>();
            snapshotPosition.put("kind", "full-reindex");
            snapshotPosition.put("capturedAt", System.currentTimeMillis());
            for (MaterialSearchAggregateRepository.MaterialIdentity identity : page) {
                documents.add(repository.reload(source, identity.getCompanyId(), identity.getMaterialGoodsId(), snapshotPosition,
                    "full-reindex", -1, -1L));
                lastId = identity.getMaterialGoodsId();
            }
            embedActive(documents);
            List<ElasticsearchMaterialStore.VersionedDocument> operations = new ArrayList<>(documents.size());
            for (MaterialSearchDocument document : documents) {
                operations.add(new ElasticsearchMaterialStore.VersionedDocument(document, 1L));
                if (document.isActive()) { indexed++; }
            }
            store.bulkUpsert(operations);
            log.info("Full reindex source={} cursor={} activeIndexed={}", source.getSourceId(), lastId, indexed);
        }
    }

    private void embedActive(List<MaterialSearchDocument> documents) {
        List<MaterialSearchDocument> active = new ArrayList<>();
        for (MaterialSearchDocument document : documents) { if (document.isActive()) { active.add(document); } }
        int batchSize = Math.max(1, properties.getEmbedding().getBatchSize());
        for (int from = 0; from < active.size(); from += batchSize) {
            int to = Math.min(active.size(), from + batchSize);
            List<String> texts = new ArrayList<>(to - from);
            for (int i = from; i < to; i++) { texts.add(active.get(i).getSemanticText()); }
            List<float[]> vectors = embeddingProvider.embedPassages(texts);
            for (int i = 0; i < vectors.size(); i++) {
                float[] vector = vectors.get(i);
                if (vector.length != properties.getEmbedding().getDimensions()) {
                    throw new EmbeddingException("Unexpected reindex embedding dimension: " + vector.length);
                }
                MaterialSearchDocument document = active.get(from + i);
                document.setEmbedding(vector);
                document.setEmbeddingModelId(embeddingProvider.modelId());
            }
        }
    }

    private Map<String, Long> captureEndOffsets() {
        Properties config = new Properties();
        config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, properties.getIndexer().getBootstrapServers());
        config.put(ConsumerConfig.GROUP_ID_CONFIG, "material-search-reindex-watermark-" + UUID.randomUUID());
        config.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        config.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(config)) {
            List<TopicPartition> partitions = new ArrayList<>();
            for (PartitionInfo info : consumer.partitionsFor(properties.getIndexer().getDirtyTopic())) {
                partitions.add(new TopicPartition(info.topic(), info.partition()));
            }
            Map<TopicPartition, Long> offsets = consumer.endOffsets(partitions);
            Map<String, Long> result = new LinkedHashMap<>();
            partitions.sort(java.util.Comparator.comparingInt(TopicPartition::partition));
            for (TopicPartition partition : partitions) { result.put(key(partition), offsets.getOrDefault(partition, 0L)); }
            return result;
        }
    }

    private void waitForBarrier(Map<String, Long> barrier) {
        long deadline = System.nanoTime() + properties.getReindex().getBarrierTimeout().toNanos();
        Properties config = new Properties();
        config.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, properties.getIndexer().getBootstrapServers());
        try (Admin admin = Admin.create(config)) {
            while (System.nanoTime() < deadline) {
                Map<TopicPartition, OffsetAndMetadata> committed = admin.listConsumerGroupOffsets(properties.getIndexer().getGroupId())
                    .partitionsToOffsetAndMetadata().get(10, TimeUnit.SECONDS);
                boolean ready = true;
                for (Map.Entry<String, Long> target : barrier.entrySet()) {
                    TopicPartition partition = parseKey(target.getKey());
                    long current = committed.get(partition) == null ? 0L : committed.get(partition).offset();
                    if (current < target.getValue()) { ready = false; break; }
                }
                if (ready) { return; }
                Thread.sleep(1_000L);
            }
            throw new IllegalStateException("Timed out waiting for material-search-indexer-v1 to reach L1 barrier " + barrier);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for reindex barrier", e);
        } catch (Exception e) {
            if (e instanceof IllegalStateException) { throw (IllegalStateException) e; }
            throw new IllegalStateException("Unable to verify reindex Kafka watermark", e);
        }
    }

    private void persist(ReindexReport report) {
        Path output = Paths.get("target", "full-reindex-watermark.json");
        try {
            Files.createDirectories(output.getParent());
            objectMapper.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), report);
        } catch (IOException e) { throw new IllegalStateException("Unable to persist reindex watermark", e); }
    }

    private String key(TopicPartition partition) { return partition.topic() + ":" + partition.partition(); }
    private TopicPartition parseKey(String value) {
        int separator = value.lastIndexOf(':');
        return new TopicPartition(value.substring(0, separator), Integer.parseInt(value.substring(separator + 1)));
    }

    public static class ReindexReport {
        public final String physicalIndex;
        public final long startedAt;
        public final long completedAt;
        public final Map<String, Long> l0;
        public final Map<String, Long> l1;
        public final Map<String, Long> sourceCounts;
        public final long snapshotActiveDocuments;
        public final long elasticsearchActiveDocuments;
        public final String status;
        public ReindexReport(String physicalIndex, long startedAt, long completedAt, Map<String, Long> l0,
            Map<String, Long> l1, Map<String, Long> sourceCounts, long snapshotActiveDocuments,
            long elasticsearchActiveDocuments, String status) {
            this.physicalIndex = physicalIndex; this.startedAt = startedAt; this.completedAt = completedAt;
            this.l0 = l0; this.l1 = l1; this.sourceCounts = sourceCounts;
            this.snapshotActiveDocuments = snapshotActiveDocuments;
            this.elasticsearchActiveDocuments = elasticsearchActiveDocuments; this.status = status;
        }
    }
}
