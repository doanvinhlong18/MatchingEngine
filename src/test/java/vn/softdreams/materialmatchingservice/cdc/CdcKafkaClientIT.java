package vn.softdreams.materialmatchingservice.cdc;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Collections;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;

class CdcKafkaClientIT {
    private static final String TOPIC = "material-goods-infra-smoke-v1";
    private static final String BROKERS = System.getenv().getOrDefault("KAFKA_BOOTSTRAP_SERVERS", "localhost:9092");

    @Test
    void kafkaClient402ProducesConsumesRebalancesAndCommitsManually() throws Exception {
        String correlationId = "normalizer-it-" + UUID.randomUUID();
        RecordMetadata produced = produce(correlationId);
        String group = "normalizer-kafka-client-it-" + UUID.randomUUID();
        long consumedOffset;
        TopicPartition consumedPartition;
        try (KafkaConsumer<String, String> first = consumer(group); KafkaConsumer<String, String> second = consumer(group)) {
            first.subscribe(Collections.singleton(TOPIC));
            second.subscribe(Collections.singleton(TOPIC));
            consumedOffset = awaitAndCommit(first, second, correlationId);
            consumedPartition = new TopicPartition(TOPIC, produced.partition());
        }
        assertCommittedAfterRestart(group, consumedPartition, consumedOffset + 1);
    }

    private RecordMetadata produce(String correlationId) throws Exception {
        Properties config = new Properties();
        config.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, BROKERS);
        config.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        config.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        config.put(ProducerConfig.ACKS_CONFIG, "all");
        config.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(config)) {
            return producer.send(new ProducerRecord<>(TOPIC, correlationId, correlationId)).get();
        }
    }

    private KafkaConsumer<String, String> consumer(String group) {
        Properties config = new Properties();
        config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, BROKERS);
        config.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        config.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        config.put(ConsumerConfig.GROUP_ID_CONFIG, group);
        config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        config.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 1);
        return new KafkaConsumer<>(config);
    }

    private long awaitAndCommit(
        KafkaConsumer<String, String> first,
        KafkaConsumer<String, String> second,
        String correlationId
    ) {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (System.nanoTime() < deadline) {
            Long offset = findAndCommit(first, correlationId);
            if (offset != null) return offset;
            offset = findAndCommit(second, correlationId);
            if (offset != null) return offset;
        }
        throw new AssertionError("Did not consume correlation ID within 30 seconds");
    }

    private Long findAndCommit(KafkaConsumer<String, String> consumer, String correlationId) {
        ConsumerRecords<String, String> records = consumer.poll(Duration.ofMillis(250));
        for (ConsumerRecord<String, String> record : records) {
            if (correlationId.equals(record.value())) {
                TopicPartition partition = new TopicPartition(record.topic(), record.partition());
                consumer.commitSync(Collections.singletonMap(partition, new OffsetAndMetadata(record.offset() + 1)));
                return record.offset();
            }
        }
        return null;
    }

    private void assertCommittedAfterRestart(String group, TopicPartition partition, long expectedOffset) {
        try (KafkaConsumer<String, String> restarted = consumer(group)) {
            OffsetAndMetadata committed = restarted.committed(Collections.singleton(partition)).get(partition);
            assertThat(committed).isNotNull();
            assertThat(committed.offset()).isGreaterThanOrEqualTo(expectedOffset);
        }
    }
}
