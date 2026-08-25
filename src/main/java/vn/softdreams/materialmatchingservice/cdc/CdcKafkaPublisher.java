package vn.softdreams.materialmatchingservice.cdc;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "material-matching.cdc.normalizer", name = "enabled", havingValue = "true")
public class CdcKafkaPublisher {
    private final KafkaProducer<String, String> producer;
    private final ObjectMapper objectMapper;
    private final CdcNormalizerProperties properties;
    private final MeterRegistry meterRegistry;

    public CdcKafkaPublisher(
        @Qualifier("cdcKafkaProducer") KafkaProducer<String, String> producer,
        ObjectMapper objectMapper,
        CdcNormalizerProperties properties,
        MeterRegistry meterRegistry
    ) {
        this.producer = producer;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.meterRegistry = meterRegistry;
    }

    public void publishDirty(List<NormalizedKafkaRecord> records) {
        List<Future<RecordMetadata>> futures = new ArrayList<>();
        for (NormalizedKafkaRecord record : records) {
            futures.add(producer.send(new ProducerRecord<>(record.getTopic(), record.getKey(), json(record.getEvent()))));
        }
        await(futures, "dirty");
        for (NormalizedKafkaRecord record : records) {
            meterRegistry.counter(
                "material_matching.cdc.normalizer.output",
                "source", record.getEvent().getSourceId(),
                "table", record.getEvent().getSourceTable(),
                "channel", "dirty"
            ).increment();
        }
    }

    public void publishRetry(
        OriginalCdcRecordV1 original,
        String retryTopic,
        int attempt,
        long firstFailureAt,
        long nextAttemptAt,
        Throwable error,
        String replayId
    ) {
        RetryMessageV1 retry = new RetryMessageV1(
            original,
            attempt,
            firstFailureAt,
            nextAttemptAt,
            error.getClass().getName(),
            safeMessage(error),
            replayId
        );
        await(
            List.of(producer.send(new ProducerRecord<>(retryTopic, retryKey(original), json(retry)))),
            "retry"
        );
        sourceCounter(original, "retry");
    }

    public void publishDlq(OriginalCdcRecordV1 original, String category, Throwable error, int attempts) {
        DlqMessageV1 dlq = new DlqMessageV1(
            original,
            category,
            error.getClass().getName(),
            safeMessage(error),
            attempts,
            System.currentTimeMillis()
        );
        await(
            List.of(producer.send(new ProducerRecord<>(properties.getDlqTopic(), retryKey(original), json(dlq)))),
            "dlq"
        );
        sourceCounter(original, "dlq");
    }

    private void sourceCounter(OriginalCdcRecordV1 original, String channel) {
        CdcSourceContext source = properties.resolveRawTopic(original.getTopic());
        meterRegistry.counter(
            "material_matching.cdc.normalizer.output",
            "source", source.getSourceId(),
            "table", source.getTable().getTableName(),
            "channel", channel
        ).increment();
    }

    private void await(List<Future<RecordMetadata>> futures, String outcome) {
        long startedAt = System.nanoTime();
        try {
            for (Future<RecordMetadata> future : futures) {
                future.get(properties.getSendTimeout().toMillis(), TimeUnit.MILLISECONDS);
            }
            meterRegistry.counter("material_matching.cdc.normalizer.publish", "outcome", outcome).increment(futures.size());
        } catch (Exception e) {
            throw new KafkaPublishException("Kafka publish failed for " + outcome, e);
        } finally {
            meterRegistry.timer("material_matching.cdc.normalizer.kafka_publish", "outcome", outcome)
                .record(System.nanoTime() - startedAt, TimeUnit.NANOSECONDS);
        }
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Unable to serialize CDC event", e);
        }
    }

    private String retryKey(OriginalCdcRecordV1 original) {
        return original.getTopic() + "|" + original.getPartition() + "|" + original.getOffset();
    }

    private String safeMessage(Throwable error) {
        String message = error.getMessage();
        if (message == null) {
            return error.getClass().getSimpleName();
        }
        return message.length() > 1000 ? message.substring(0, 1000) : message;
    }
}
