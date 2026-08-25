package vn.softdreams.materialmatchingservice.search;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import vn.softdreams.materialmatchingservice.cdc.DlqMessageV1;
import vn.softdreams.materialmatchingservice.cdc.KafkaPublishException;
import vn.softdreams.materialmatchingservice.cdc.OriginalCdcRecordV1;
import vn.softdreams.materialmatchingservice.cdc.RetryMessageV1;

@Component
@ConditionalOnProperty(prefix = "material-matching.search.indexer", name = "enabled", havingValue = "true")
public class MaterialSearchIndexerPublisher {
    private final KafkaProducer<String, String> producer;
    private final ObjectMapper objectMapper;
    private final MaterialSearchProperties properties;
    private final MeterRegistry meterRegistry;

    public MaterialSearchIndexerPublisher(
        @Qualifier("materialSearchKafkaProducer") KafkaProducer<String, String> producer, ObjectMapper objectMapper,
        MaterialSearchProperties properties, MeterRegistry meterRegistry) {
        this.producer = producer;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.meterRegistry = meterRegistry;
    }

    public void publishRetry(OriginalCdcRecordV1 original, String topic, int attempt, long firstFailureAt,
        long nextAttemptAt, Throwable error, String replayId) {
        RetryMessageV1 value = new RetryMessageV1(original, attempt, firstFailureAt, nextAttemptAt,
            error.getClass().getName(), safeMessage(error), replayId);
        publish(topic, key(original), value, "retry");
    }

    public void publishDlq(OriginalCdcRecordV1 original, String category, Throwable error, int attempts) {
        DlqMessageV1 value = new DlqMessageV1(original, category, error.getClass().getName(),
            safeMessage(error), attempts, System.currentTimeMillis());
        publish(properties.getIndexer().getDlqTopic(), key(original), value, "dlq");
    }

    private void publish(String topic, String key, Object value, String channel) {
        try {
            producer.send(new ProducerRecord<>(topic, key, json(value)))
                .get(properties.getIndexer().getSendTimeout().toMillis(), TimeUnit.MILLISECONDS);
            meterRegistry.counter("material_matching.search.indexer.publish", "channel", channel).increment();
        } catch (Exception e) {
            throw new KafkaPublishException("Indexer Kafka publish failed for " + channel, e);
        }
    }

    private String json(Object value) {
        try { return objectMapper.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Unable to serialize indexer handoff", e); }
    }

    private static String key(OriginalCdcRecordV1 record) {
        return record.getTopic() + "|" + record.getPartition() + "|" + record.getOffset();
    }

    private static String safeMessage(Throwable error) {
        String value = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        return value.length() <= 1000 ? value : value.substring(0, 1000);
    }
}
