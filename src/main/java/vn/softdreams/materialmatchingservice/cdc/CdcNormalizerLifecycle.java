package vn.softdreams.materialmatchingservice.cdc;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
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

@Component
@ConditionalOnExpression(
    "${material-matching.cdc.normalizer.enabled:false} && ${material-matching.cdc.normalizer.workers-enabled:true}"
)
public class CdcNormalizerLifecycle implements SmartLifecycle {
    private static final Logger log = LoggerFactory.getLogger(CdcNormalizerLifecycle.class);
    private static final long[] IMMEDIATE_RETRY_DELAYS_MS = { 1000L, 5000L, 15000L };

    private final CdcNormalizerProperties properties;
    private final CdcChangeMapper mapper;
    private final CdcKafkaPublisher publisher;
    private final CdcFailureClassifier failureClassifier;
    private final ObjectMapper objectMapper;
    private final MeterRegistry meterRegistry;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger activeWorkers = new AtomicInteger();
    private final AtomicInteger pausedPartitions = new AtomicInteger();
    private final AtomicLong lastSuccessTimestamp = new AtomicLong();
    private final List<KafkaConsumer<String, String>> consumers = new CopyOnWriteArrayList<>();
    private ExecutorService rawExecutor;
    private ExecutorService retryExecutor;

    public CdcNormalizerLifecycle(
        CdcNormalizerProperties properties,
        CdcChangeMapper mapper,
        CdcKafkaPublisher publisher,
        CdcFailureClassifier failureClassifier,
        ObjectMapper objectMapper,
        MeterRegistry meterRegistry
    ) {
        this.properties = properties;
        this.mapper = mapper;
        this.publisher = publisher;
        this.failureClassifier = failureClassifier;
        this.objectMapper = objectMapper;
        this.meterRegistry = meterRegistry;
        Gauge.builder("material_matching.cdc.normalizer.workers", activeWorkers, AtomicInteger::get).register(meterRegistry);
        Gauge.builder("material_matching.cdc.normalizer.paused_partitions", pausedPartitions, AtomicInteger::get).register(meterRegistry);
        Gauge.builder("material_matching.cdc.normalizer.last_success_timestamp", lastSuccessTimestamp, AtomicLong::get).register(meterRegistry);
    }

    @Override
    public synchronized void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        if (properties.getSources().isEmpty()) {
            running.set(false);
            throw new IllegalStateException("CDC normalizer is enabled but no sources are configured");
        }
        rawExecutor = Executors.newFixedThreadPool(properties.getConcurrency(), runnable -> {
            Thread thread = new Thread(runnable);
            thread.setName("cdc-normalizer-raw-" + thread.getId());
            thread.setDaemon(true);
            return thread;
        });
        retryExecutor = Executors.newFixedThreadPool(properties.getRetryConcurrency(), runnable -> {
            Thread thread = new Thread(runnable);
            thread.setName("cdc-normalizer-retry-" + thread.getId());
            thread.setDaemon(true);
            return thread;
        });
        for (int i = 0; i < properties.getConcurrency(); i++) {
            final int workerId = i;
            rawExecutor.submit(() -> runRawWorker(workerId));
        }
        for (int i = 0; i < properties.getRetryConcurrency(); i++) {
            final int workerId = i;
            retryExecutor.submit(() -> runRetryWorker(workerId));
        }
        log.info(
            "Started CDC normalizer group={} rawWorkers={} retryWorkers={} topics={}",
            properties.getGroupId(),
            properties.getConcurrency(),
            properties.getRetryConcurrency(),
            properties.rawTopics()
        );
    }

    private void runRawWorker(int workerId) {
        while (running.get()) {
            KafkaConsumer<String, String> consumer = createConsumer(properties.getGroupId(), "raw-" + workerId);
            consumers.add(consumer);
            activeWorkers.incrementAndGet();
            try {
                consumer.subscribe(properties.rawTopics());
                while (running.get()) {
                    ConsumerRecords<String, String> records = consumer.poll(properties.getPollTimeout());
                    for (ConsumerRecord<String, String> record : records) {
                        handleRawRecord(consumer, record);
                    }
                }
            } catch (WakeupException e) {
                if (running.get()) {
                    log.error("Unexpected wakeup in raw CDC worker {}; reconnecting", workerId, e);
                    meterRegistry.counter("material_matching.cdc.normalizer.worker_failures", "type", "raw").increment();
                }
            } catch (Exception e) {
                log.error("Raw CDC worker {} failed; uncommitted offsets will be replayed after reconnect", workerId, e);
                meterRegistry.counter("material_matching.cdc.normalizer.worker_failures", "type", "raw").increment();
            } finally {
                closeConsumer(consumer);
            }
            if (running.get()) {
                sleep(1000L);
            }
        }
    }

    void handleRawRecord(KafkaConsumer<String, String> consumer, ConsumerRecord<String, String> record) {
        OriginalCdcRecordV1 original = OriginalCdcRecordV1.from(record);
        int attempt = 0;
        long firstFailureAt = 0L;
        while (running.get()) {
            try {
                publisher.publishDirty(mapper.map(record));
                commit(consumer, record);
                markSuccess("raw");
                return;
            } catch (PoisonCdcRecordException poison) {
                if (publishDlqAndCommit(consumer, record, original, "POISON", poison, attempt + 1)) {
                    return;
                }
            } catch (KafkaPublishException kafkaFailure) {
                seekForReplay(consumer, record, kafkaFailure);
                return;
            } catch (RuntimeException error) {
                if (failureClassifier.isTransient(error)) {
                    if (firstFailureAt == 0L) {
                        firstFailureAt = System.currentTimeMillis();
                    }
                    if (attempt < IMMEDIATE_RETRY_DELAYS_MS.length) {
                        sleep(IMMEDIATE_RETRY_DELAYS_MS[attempt]);
                        attempt++;
                        meterRegistry.counter("material_matching.cdc.normalizer.retries", "tier", "immediate").increment();
                        continue;
                    }
                    try {
                        publisher.publishRetry(
                            original,
                            properties.getRetryOneMinuteTopic(),
                            attempt + 1,
                            firstFailureAt,
                            System.currentTimeMillis() + Duration.ofMinutes(1).toMillis(),
                            error,
                            null
                        );
                        commit(consumer, record);
                        meterRegistry.counter("material_matching.cdc.normalizer.retries", "tier", "1m").increment();
                        return;
                    } catch (KafkaPublishException publishFailure) {
                        seekForReplay(consumer, record, publishFailure);
                        return;
                    }
                }
                pauseUnknown(consumer, record, original, error, attempt + 1);
                return;
            }
        }
    }

    private void runRetryWorker(int workerId) {
        while (running.get()) {
            KafkaConsumer<String, String> consumer = createConsumer(properties.getRetryGroupId(), "retry-" + workerId);
            consumers.add(consumer);
            activeWorkers.incrementAndGet();
            Map<TopicPartition, Long> pausedUntil = new HashMap<>();
            try {
                consumer.subscribe(retryTopics());
                while (running.get()) {
                    resumeDuePartitions(consumer, pausedUntil);
                    ConsumerRecords<String, String> records = consumer.poll(properties.getPollTimeout());
                    for (ConsumerRecord<String, String> record : records) {
                        handleRetryRecord(consumer, record, pausedUntil);
                    }
                }
            } catch (WakeupException e) {
                if (running.get()) {
                    log.error("Unexpected wakeup in retry CDC worker {}; reconnecting", workerId, e);
                    meterRegistry.counter("material_matching.cdc.normalizer.worker_failures", "type", "retry").increment();
                }
            } catch (Exception e) {
                log.error("Retry CDC worker {} failed; uncommitted offsets will be replayed after reconnect", workerId, e);
                meterRegistry.counter("material_matching.cdc.normalizer.worker_failures", "type", "retry").increment();
            } finally {
                closeConsumer(consumer);
            }
            if (running.get()) {
                sleep(1000L);
            }
        }
    }

    private void handleRetryRecord(
        KafkaConsumer<String, String> consumer,
        ConsumerRecord<String, String> retryRecord,
        Map<TopicPartition, Long> pausedUntil
    ) {
        final RetryMessageV1 retry;
        try {
            retry = objectMapper.readValue(retryRecord.value(), RetryMessageV1.class);
            validateRetry(retry);
        } catch (Exception invalidEnvelope) {
            OriginalCdcRecordV1 retryAsOriginal = OriginalCdcRecordV1.from(retryRecord);
            publishDlqAndCommit(consumer, retryRecord, retryAsOriginal, "RETRY_ENVELOPE_POISON", invalidEnvelope, 1);
            return;
        }

        if (retry.getNextAttemptAt() > System.currentTimeMillis()) {
            TopicPartition partition = new TopicPartition(retryRecord.topic(), retryRecord.partition());
            consumer.seek(partition, retryRecord.offset());
            consumer.pause(Collections.singleton(partition));
            pausedUntil.put(partition, retry.getNextAttemptAt());
            return;
        }

        ConsumerRecord<String, String> originalRecord = retry.getOriginal().toConsumerRecord();
        try {
            publisher.publishDirty(mapper.map(originalRecord));
            commit(consumer, retryRecord);
            markSuccess("retry");
        } catch (PoisonCdcRecordException poison) {
            publishDlqAndCommit(consumer, retryRecord, retry.getOriginal(), "POISON_AFTER_RETRY", poison, retry.getAttempt());
        } catch (KafkaPublishException kafkaFailure) {
            seekForReplay(consumer, retryRecord, kafkaFailure);
        } catch (RuntimeException error) {
            if (failureClassifier.isTransient(error)) {
                String nextTopic = nextRetryTopic(retryRecord.topic());
                long delayMs = retryDelay(nextTopic);
                try {
                    publisher.publishRetry(
                        retry.getOriginal(),
                        nextTopic,
                        retry.getAttempt() + 1,
                        retry.getFirstFailureAt(),
                        System.currentTimeMillis() + delayMs,
                        error,
                        retry.getReplayId()
                    );
                    commit(consumer, retryRecord);
                    meterRegistry.counter("material_matching.cdc.normalizer.retries", "tier", retryTier(nextTopic)).increment();
                } catch (KafkaPublishException publishFailure) {
                    seekForReplay(consumer, retryRecord, publishFailure);
                }
                return;
            }
            pauseUnknown(consumer, retryRecord, retry.getOriginal(), error, retry.getAttempt());
        }
    }

    private boolean publishDlqAndCommit(
        KafkaConsumer<String, String> consumer,
        ConsumerRecord<String, String> consumedRecord,
        OriginalCdcRecordV1 original,
        String category,
        Throwable error,
        int attempts
    ) {
        try {
            publisher.publishDlq(original, category, error, attempts);
            commit(consumer, consumedRecord);
            meterRegistry.counter("material_matching.cdc.normalizer.dlq", "category", category).increment();
            return true;
        } catch (KafkaPublishException publishFailure) {
            seekForReplay(consumer, consumedRecord, publishFailure);
            return false;
        }
    }

    private void pauseUnknown(
        KafkaConsumer<String, String> consumer,
        ConsumerRecord<String, String> consumedRecord,
        OriginalCdcRecordV1 original,
        RuntimeException error,
        int attempts
    ) {
        try {
            publisher.publishDlq(original, "UNKNOWN_PAUSED", error, attempts);
        } catch (KafkaPublishException publishFailure) {
            seekForReplay(consumer, consumedRecord, publishFailure);
            return;
        }
        TopicPartition partition = new TopicPartition(consumedRecord.topic(), consumedRecord.partition());
        consumer.seek(partition, consumedRecord.offset());
        consumer.pause(Collections.singleton(partition));
        pausedPartitions.incrementAndGet();
        meterRegistry.counter("material_matching.cdc.normalizer.pauses", "reason", "unknown").increment();
        log.error(
            "Paused CDC partition {} at offset {} after unknown error {}; raw value was not logged",
            partition,
            consumedRecord.offset(),
            error.getClass().getName()
        );
    }

    private void commit(KafkaConsumer<String, String> consumer, ConsumerRecord<String, String> record) {
        TopicPartition partition = new TopicPartition(record.topic(), record.partition());
        try {
            consumer.commitSync(Collections.singletonMap(partition, new OffsetAndMetadata(record.offset() + 1)));
        } catch (RuntimeException commitFailure) {
            throw new KafkaPublishException("Kafka source offset commit failed", commitFailure);
        }
    }

    private void seekForReplay(
        KafkaConsumer<String, String> consumer,
        ConsumerRecord<String, String> record,
        Throwable error
    ) {
        TopicPartition partition = new TopicPartition(record.topic(), record.partition());
        if (consumer.assignment().contains(partition)) {
            consumer.seek(partition, record.offset());
        }
        meterRegistry.counter("material_matching.cdc.normalizer.kafka_publish_failures").increment();
        log.warn(
            "CDC record {}-{}@{} was not committed and will be replayed: {}",
            record.topic(),
            record.partition(),
            record.offset(),
            error.getClass().getSimpleName()
        );
        sleep(1000L);
    }

    private void resumeDuePartitions(KafkaConsumer<String, String> consumer, Map<TopicPartition, Long> pausedUntil) {
        long now = System.currentTimeMillis();
        List<TopicPartition> due = new ArrayList<>();
        for (Map.Entry<TopicPartition, Long> entry : pausedUntil.entrySet()) {
            if (entry.getValue() <= now && consumer.assignment().contains(entry.getKey())) {
                due.add(entry.getKey());
            }
        }
        if (!due.isEmpty()) {
            consumer.resume(due);
            for (TopicPartition partition : due) {
                pausedUntil.remove(partition);
            }
        }
    }

    private KafkaConsumer<String, String> createConsumer(String groupId, String workerId) {
        Properties config = new Properties();
        config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, properties.getBootstrapServers());
        config.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        config.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        config.put(ConsumerConfig.GROUP_ID_CONFIG, groupId);
        config.put(ConsumerConfig.CLIENT_ID_CONFIG, groupId + "-" + workerId);
        config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        config.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 1);
        config.put(ConsumerConfig.MAX_POLL_INTERVAL_MS_CONFIG, Math.toIntExact(properties.getMaxPollInterval().toMillis()));
        config.put(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed");
        return new KafkaConsumer<>(config);
    }

    private Collection<String> retryTopics() {
        return List.of(
            properties.getRetryOneMinuteTopic(),
            properties.getRetryTenMinutesTopic(),
            properties.getRetryOneHourTopic()
        );
    }

    private String nextRetryTopic(String currentTopic) {
        if (properties.getRetryOneMinuteTopic().equals(currentTopic)) {
            return properties.getRetryTenMinutesTopic();
        }
        return properties.getRetryOneHourTopic();
    }

    private long retryDelay(String topic) {
        if (properties.getRetryTenMinutesTopic().equals(topic)) {
            return Duration.ofMinutes(10).toMillis();
        }
        if (properties.getRetryOneHourTopic().equals(topic)) {
            return Duration.ofHours(1).toMillis();
        }
        return Duration.ofMinutes(1).toMillis();
    }

    private String retryTier(String topic) {
        if (properties.getRetryTenMinutesTopic().equals(topic)) {
            return "10m";
        }
        if (properties.getRetryOneHourTopic().equals(topic)) {
            return "1h";
        }
        return "1m";
    }

    private void validateRetry(RetryMessageV1 retry) {
        if (
            retry == null ||
            retry.getSchemaVersion() != 1 ||
            retry.getOriginal() == null ||
            retry.getOriginal().getTopic() == null ||
            retry.getOriginal().getValue() == null
        ) {
            throw new PoisonCdcRecordException("Invalid retry envelope");
        }
    }

    private void markSuccess(String path) {
        lastSuccessTimestamp.set(System.currentTimeMillis());
        meterRegistry.counter("material_matching.cdc.normalizer.success", "path", path).increment();
    }

    protected void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void closeConsumer(KafkaConsumer<String, String> consumer) {
        consumers.remove(consumer);
        activeWorkers.decrementAndGet();
        try {
            consumer.close(Duration.ofSeconds(5));
        } catch (Exception e) {
            log.warn("Unable to close CDC Kafka consumer cleanly", e);
        }
    }

    @Override
    public synchronized void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        for (KafkaConsumer<String, String> consumer : consumers) {
            consumer.wakeup();
        }
        shutdown(rawExecutor);
        shutdown(retryExecutor);
        log.info("Stopped CDC normalizer");
    }

    @Override
    public void stop(Runnable callback) {
        stop();
        callback.run();
    }

    private void shutdown(ExecutorService executor) {
        if (executor == null) {
            return;
        }
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }

    @Override
    public int getPhase() {
        return 0;
    }
}
