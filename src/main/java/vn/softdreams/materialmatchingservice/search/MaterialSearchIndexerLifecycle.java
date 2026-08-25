package vn.softdreams.materialmatchingservice.search;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Gauge;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import vn.softdreams.materialmatchingservice.cdc.KafkaPublishException;
import vn.softdreams.materialmatchingservice.cdc.OriginalCdcRecordV1;
import vn.softdreams.materialmatchingservice.cdc.PoisonCdcRecordException;
import vn.softdreams.materialmatchingservice.cdc.RetryMessageV1;

@Component
@ConditionalOnExpression("${material-matching.search.indexer.enabled:false} && ${material-matching.search.indexer.workers-enabled:true}")
public class MaterialSearchIndexerLifecycle implements SmartLifecycle {
    private static final Logger log = LoggerFactory.getLogger(MaterialSearchIndexerLifecycle.class);
    private static final long[] FAST_RETRY_MS = { 1_000L, 5_000L, 15_000L };

    private final MaterialSearchProperties properties;
    private final MaterialSearchIndexerService indexer;
    private final MaterialSearchIndexerPublisher publisher;
    private final SearchFailureClassifier classifier;
    private final ElasticsearchMaterialStore store;
    private final ObjectMapper objectMapper;
    private final MeterRegistry meterRegistry;
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicInteger pausedPartitions = new AtomicInteger();
    private final List<KafkaConsumer<String, String>> consumers = new CopyOnWriteArrayList<>();
    private ExecutorService rawExecutor;
    private ExecutorService retryExecutor;

    public MaterialSearchIndexerLifecycle(MaterialSearchProperties properties, MaterialSearchIndexerService indexer,
        MaterialSearchIndexerPublisher publisher, SearchFailureClassifier classifier, ElasticsearchMaterialStore store,
        ObjectMapper objectMapper, MeterRegistry meterRegistry) {
        this.properties = properties;
        this.indexer = indexer;
        this.publisher = publisher;
        this.classifier = classifier;
        this.store = store;
        this.objectMapper = objectMapper;
        this.meterRegistry = meterRegistry;
        Gauge.builder("material_matching.search.indexer.paused_partitions", pausedPartitions, AtomicInteger::get)
            .register(meterRegistry);
    }

    @Override public void start() {
        if (!running.compareAndSet(false, true)) { return; }
        store.ensureInitialIndex();
        int rawWorkers = Math.max(1, properties.getIndexer().getConcurrency());
        int retryWorkers = Math.max(1, properties.getIndexer().getRetryConcurrency());
        rawExecutor = Executors.newFixedThreadPool(rawWorkers, named("material-index-raw-"));
        retryExecutor = Executors.newFixedThreadPool(retryWorkers, named("material-index-retry-"));
        for (int i = 0; i < rawWorkers; i++) { final int id = i; rawExecutor.submit(() -> runRawWorker(id)); }
        for (int i = 0; i < retryWorkers; i++) { final int id = i; retryExecutor.submit(() -> runRetryWorker(id)); }
        log.info("Started material search indexer group={} workers={}/{}", properties.getIndexer().getGroupId(), rawWorkers, retryWorkers);
    }

    private void runRawWorker(int workerId) {
        try (KafkaConsumer<String, String> consumer = consumer(properties.getIndexer().getGroupId(), "raw-" + workerId,
            properties.getIndexer().getMaxPollRecords())) {
            consumers.add(consumer);
            consumer.subscribe(Collections.singletonList(properties.getIndexer().getDirtyTopic()));
            while (running.get()) {
                ConsumerRecords<String, String> records = consumer.poll(properties.getIndexer().getPollTimeout());
                for (TopicPartition partition : records.partitions()) {
                    processRawPartition(consumer, partition, records.records(partition));
                }
            }
        } catch (WakeupException expected) {
            if (running.get()) { log.warn("Unexpected wakeup in raw index worker {}", workerId, expected); }
        } catch (RuntimeException error) {
            if (running.get()) { log.error("Raw index worker {} stopped; it will be recreated", workerId, error); runRawWorker(workerId); }
        }
    }

    private void processRawPartition(KafkaConsumer<String, String> consumer, TopicPartition partition,
        List<ConsumerRecord<String, String>> records) {
        if (records.isEmpty() || consumer.paused().contains(partition)) { return; }
        List<Prepared> prepared = new ArrayList<>(records.size());
        Map<String, Long> latestByAggregate = new HashMap<>();
        for (ConsumerRecord<String, String> record : records) {
            try {
                MaterialDirtyEvent event = indexer.parse(record);
                prepared.add(Prepared.valid(record, event));
                latestByAggregate.put(event.aggregateKey(), record.offset());
            } catch (PoisonCdcRecordException poison) {
                prepared.add(Prepared.poison(record, poison));
            } catch (RuntimeException unknown) {
                prepared.add(Prepared.unknown(record, unknown));
            }
        }
        boolean pause = false;
        boolean replay = false;
        for (Prepared item : prepared) {
            if (item.event != null && latestByAggregate.get(item.event.aggregateKey()) != item.record.offset()) {
                meterRegistry.counter("material_matching.search.indexer", "outcome", "coalesced").increment();
                continue;
            }
            Outcome outcome = processPrepared(item);
            if (outcome == Outcome.PAUSE) { pause = true; break; }
            if (outcome == Outcome.REPLAY) { replay = true; break; }
        }
        if (pause || replay) {
            consumer.seek(partition, records.get(0).offset());
            if (pause) {
                consumer.pause(Collections.singleton(partition));
                pausedPartitions.incrementAndGet();
            }
            return;
        }
        long nextOffset = records.get(records.size() - 1).offset() + 1L;
        consumer.commitSync(Collections.singletonMap(partition, new OffsetAndMetadata(nextOffset)));
    }

    private Outcome processPrepared(Prepared item) {
        OriginalCdcRecordV1 original = OriginalCdcRecordV1.from(item.record);
        if (item.poison != null) {
            try { publisher.publishDlq(original, "POISON", item.poison, 0); return Outcome.HANDLED; }
            catch (KafkaPublishException e) { return Outcome.REPLAY; }
        }
        if (item.unknown != null) { return pauseUnknown(original, item.unknown); }
        long firstFailureAt = 0L;
        for (int attempt = 0; attempt <= FAST_RETRY_MS.length; attempt++) {
            try {
                indexer.index(item.record, item.event);
                meterRegistry.counter("material_matching.search.indexer.input", "outcome", "success").increment();
                return Outcome.HANDLED;
            } catch (PoisonCdcRecordException poison) {
                try { publisher.publishDlq(original, "POISON", poison, attempt); return Outcome.HANDLED; }
                catch (KafkaPublishException e) { return Outcome.REPLAY; }
            } catch (RuntimeException error) {
                if (!classifier.isTransient(error)) { return pauseUnknown(original, error); }
                if (firstFailureAt == 0L) { firstFailureAt = System.currentTimeMillis(); }
                if (attempt < FAST_RETRY_MS.length) {
                    if (!sleep(FAST_RETRY_MS[attempt])) { return Outcome.REPLAY; }
                    continue;
                }
                try {
                    publisher.publishRetry(original, properties.getIndexer().getRetryOneMinuteTopic(), attempt + 1,
                        firstFailureAt, System.currentTimeMillis() + Duration.ofMinutes(1).toMillis(), error, null);
                    meterRegistry.counter("material_matching.search.indexer.retry", "tier", "1m").increment();
                    return Outcome.HANDLED;
                } catch (KafkaPublishException e) { return Outcome.REPLAY; }
            }
        }
        return Outcome.REPLAY;
    }

    private Outcome pauseUnknown(OriginalCdcRecordV1 original, RuntimeException error) {
        try { publisher.publishDlq(original, "UNKNOWN_PAUSED", error, 0); }
        catch (KafkaPublishException publishFailure) { log.error("Unable to persist unknown indexer failure", publishFailure); }
        log.error("Pausing index partition at {}-{}@{}", original.getTopic(), original.getPartition(), original.getOffset(), error);
        return Outcome.PAUSE;
    }

    private void runRetryWorker(int workerId) {
        try (KafkaConsumer<String, String> consumer = consumer(properties.getIndexer().getRetryGroupId(), "retry-" + workerId, 1)) {
            consumers.add(consumer);
            consumer.subscribe(retryTopics());
            Map<TopicPartition, Long> pausedUntil = new HashMap<>();
            while (running.get()) {
                resumeDue(consumer, pausedUntil);
                ConsumerRecords<String, String> records = consumer.poll(properties.getIndexer().getPollTimeout());
                for (ConsumerRecord<String, String> record : records) { processRetry(consumer, record, pausedUntil); }
            }
        } catch (WakeupException expected) {
            if (running.get()) { log.warn("Unexpected wakeup in retry index worker {}", workerId, expected); }
        } catch (RuntimeException error) {
            if (running.get()) { log.error("Retry index worker {} stopped; it will be recreated", workerId, error); runRetryWorker(workerId); }
        }
    }

    private void processRetry(KafkaConsumer<String, String> consumer, ConsumerRecord<String, String> record,
        Map<TopicPartition, Long> pausedUntil) {
        TopicPartition partition = new TopicPartition(record.topic(), record.partition());
        RetryMessageV1 retry;
        try {
            retry = objectMapper.readValue(record.value(), RetryMessageV1.class);
            if (retry.getSchemaVersion() != 1 || retry.getOriginal() == null) { throw new IllegalArgumentException("Invalid retry envelope"); }
        } catch (Exception poison) {
            try { publisher.publishDlq(OriginalCdcRecordV1.from(record), "POISON_RETRY_ENVELOPE", poison, 0); commit(consumer, record); }
            catch (KafkaPublishException e) { consumer.seek(partition, record.offset()); }
            return;
        }
        if (retry.getNextAttemptAt() > System.currentTimeMillis()) {
            consumer.seek(partition, record.offset());
            consumer.pause(Collections.singleton(partition));
            pausedUntil.put(partition, retry.getNextAttemptAt());
            return;
        }
        ConsumerRecord<String, String> original = retry.getOriginal().toConsumerRecord();
        try {
            MaterialDirtyEvent event = indexer.parse(original);
            indexer.index(original, event);
            commit(consumer, record);
        } catch (PoisonCdcRecordException poison) {
            try { publisher.publishDlq(retry.getOriginal(), "POISON", poison, retry.getAttempt()); commit(consumer, record); }
            catch (KafkaPublishException e) { consumer.seek(partition, record.offset()); }
        } catch (RuntimeException error) {
            if (!classifier.isTransient(error)) {
                pauseUnknown(retry.getOriginal(), error);
                consumer.seek(partition, record.offset());
                consumer.pause(Collections.singleton(partition));
                pausedPartitions.incrementAndGet();
                return;
            }
            String nextTopic = nextRetryTopic(record.topic());
            try {
                publisher.publishRetry(retry.getOriginal(), nextTopic, retry.getAttempt() + 1, retry.getFirstFailureAt(),
                    System.currentTimeMillis() + retryDelay(nextTopic), error, retry.getReplayId());
                commit(consumer, record);
                meterRegistry.counter("material_matching.search.indexer.retry", "tier", retryTier(nextTopic)).increment();
            } catch (KafkaPublishException e) { consumer.seek(partition, record.offset()); }
        }
    }

    private KafkaConsumer<String, String> consumer(String groupId, String suffix, int maxPollRecords) {
        Properties config = new Properties();
        config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, properties.getIndexer().getBootstrapServers());
        config.put(ConsumerConfig.GROUP_ID_CONFIG, groupId);
        config.put(ConsumerConfig.CLIENT_ID_CONFIG, groupId + "-" + suffix);
        config.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        config.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        config.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, maxPollRecords);
        config.put(
            ConsumerConfig.MAX_POLL_INTERVAL_MS_CONFIG,
            Math.toIntExact(properties.getIndexer().getMaxPollInterval().toMillis())
        );
        return new KafkaConsumer<>(config);
    }

    private List<String> retryTopics() {
        return Arrays.asList(properties.getIndexer().getRetryOneMinuteTopic(), properties.getIndexer().getRetryTenMinutesTopic(),
            properties.getIndexer().getRetryOneHourTopic());
    }

    private String nextRetryTopic(String current) {
        if (properties.getIndexer().getRetryOneMinuteTopic().equals(current)) { return properties.getIndexer().getRetryTenMinutesTopic(); }
        return properties.getIndexer().getRetryOneHourTopic();
    }

    private long retryDelay(String topic) {
        if (properties.getIndexer().getRetryTenMinutesTopic().equals(topic)) { return Duration.ofMinutes(10).toMillis(); }
        if (properties.getIndexer().getRetryOneHourTopic().equals(topic)) { return Duration.ofHours(1).toMillis(); }
        return Duration.ofMinutes(1).toMillis();
    }

    private String retryTier(String topic) {
        if (properties.getIndexer().getRetryTenMinutesTopic().equals(topic)) { return "10m"; }
        if (properties.getIndexer().getRetryOneHourTopic().equals(topic)) { return "1h"; }
        return "1m";
    }

    private void resumeDue(KafkaConsumer<String, String> consumer, Map<TopicPartition, Long> pausedUntil) {
        long now = System.currentTimeMillis();
        Set<TopicPartition> assigned = consumer.assignment();
        List<TopicPartition> due = new ArrayList<>();
        pausedUntil.entrySet().removeIf(entry -> {
            if (entry.getValue() <= now && assigned.contains(entry.getKey())) { due.add(entry.getKey()); return true; }
            return !assigned.contains(entry.getKey());
        });
        if (!due.isEmpty()) { consumer.resume(due); }
    }

    private static void commit(KafkaConsumer<String, String> consumer, ConsumerRecord<String, String> record) {
        TopicPartition partition = new TopicPartition(record.topic(), record.partition());
        consumer.commitSync(Collections.singletonMap(partition, new OffsetAndMetadata(record.offset() + 1L)));
    }

    private boolean sleep(long millis) {
        try { Thread.sleep(millis); return running.get(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
    }

    @Override public void stop() {
        if (!running.compareAndSet(true, false)) { return; }
        consumers.forEach(KafkaConsumer::wakeup);
        shutdown(rawExecutor); shutdown(retryExecutor);
        consumers.clear();
        pausedPartitions.set(0);
    }

    private static void shutdown(ExecutorService executor) {
        if (executor == null) { return; }
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) { executor.shutdownNow(); }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
    }

    private static java.util.concurrent.ThreadFactory named(String prefix) {
        java.util.concurrent.atomic.AtomicInteger counter = new java.util.concurrent.atomic.AtomicInteger();
        return task -> { Thread thread = new Thread(task, prefix + counter.incrementAndGet()); thread.setDaemon(true); return thread; };
    }

    @Override public boolean isRunning() { return running.get(); }
    @Override public boolean isAutoStartup() { return true; }
    @Override public int getPhase() { return 100; }

    private enum Outcome { HANDLED, REPLAY, PAUSE }

    private static class Prepared {
        private final ConsumerRecord<String, String> record;
        private final MaterialDirtyEvent event;
        private final PoisonCdcRecordException poison;
        private final RuntimeException unknown;
        private Prepared(ConsumerRecord<String, String> record, MaterialDirtyEvent event,
            PoisonCdcRecordException poison, RuntimeException unknown) {
            this.record = record; this.event = event; this.poison = poison; this.unknown = unknown;
        }
        static Prepared valid(ConsumerRecord<String, String> record, MaterialDirtyEvent event) { return new Prepared(record, event, null, null); }
        static Prepared poison(ConsumerRecord<String, String> record, PoisonCdcRecordException error) { return new Prepared(record, null, error, null); }
        static Prepared unknown(ConsumerRecord<String, String> record, RuntimeException error) { return new Prepared(record, null, null, error); }
    }
}
