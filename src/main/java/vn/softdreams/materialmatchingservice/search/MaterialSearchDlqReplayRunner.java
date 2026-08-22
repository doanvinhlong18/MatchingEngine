package vn.softdreams.materialmatchingservice.search;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Collections;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import vn.softdreams.materialmatchingservice.cdc.DlqMessageV1;
import vn.softdreams.materialmatchingservice.cdc.OriginalCdcRecordV1;

@Component
@ConditionalOnProperty(prefix = "material-matching.search.indexer.dlq-replay", name = "enabled", havingValue = "true")
@Order(Ordered.LOWEST_PRECEDENCE)
public class MaterialSearchDlqReplayRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(MaterialSearchDlqReplayRunner.class);
    private final MaterialSearchProperties properties;
    private final MaterialSearchIndexerPublisher publisher;
    private final ObjectMapper objectMapper;
    private final ConfigurableApplicationContext context;

    public MaterialSearchDlqReplayRunner(MaterialSearchProperties properties, MaterialSearchIndexerPublisher publisher,
        ObjectMapper objectMapper, ConfigurableApplicationContext context) {
        this.properties = properties; this.publisher = publisher; this.objectMapper = objectMapper; this.context = context;
    }

    @Override public void run(ApplicationArguments args) throws Exception {
        MaterialSearchProperties.DlqReplay filter = properties.getIndexer().getDlqReplay();
        String replayId = UUID.randomUUID().toString();
        int matched = 0;
        long lastRecordAt = System.currentTimeMillis();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(consumerProperties(replayId))) {
            consumer.subscribe(Collections.singleton(properties.getIndexer().getDlqTopic()));
            while (matched < filter.getMaxMessages() &&
                System.currentTimeMillis() - lastRecordAt < filter.getIdleTimeout().toMillis()) {
                ConsumerRecords<String, String> records = consumer.poll(Duration.ofMillis(500));
                if (!records.isEmpty()) { lastRecordAt = System.currentTimeMillis(); }
                for (ConsumerRecord<String, String> record : records) {
                    DlqMessageV1 dlq = objectMapper.readValue(record.value(), DlqMessageV1.class);
                    if (!matches(dlq, filter)) { continue; }
                    matched++;
                    OriginalCdcRecordV1 original = dlq.getOriginal();
                    log.info("Index DLQ replay candidate replayId={} topic={} partition={} offset={} category={} execute={}",
                        replayId, original.getTopic(), original.getPartition(), original.getOffset(), dlq.getCategory(), filter.isExecute());
                    if (filter.isExecute()) {
                        long now = System.currentTimeMillis();
                        publisher.publishRetry(original, properties.getIndexer().getRetryOneMinuteTopic(), 1, now, now,
                            new IllegalStateException("Operator index DLQ replay " + replayId), replayId);
                    }
                    if (matched >= filter.getMaxMessages()) { break; }
                }
            }
        }
        log.info("Index DLQ replay completed replayId={} matched={} execute={}", replayId, matched, filter.isExecute());
        int exitCode = SpringApplication.exit(context, () -> 0);
        System.exit(exitCode);
    }

    private boolean matches(DlqMessageV1 dlq, MaterialSearchProperties.DlqReplay filter) {
        if (dlq == null || dlq.getOriginal() == null) { return false; }
        OriginalCdcRecordV1 original = dlq.getOriginal();
        return (isBlank(filter.getSourceId()) || (original.getKey() != null && original.getKey().startsWith(filter.getSourceId() + "|"))) &&
            (filter.getTopic() == null || filter.getTopic().equals(original.getTopic())) &&
            (filter.getPartition() == null || filter.getPartition() == original.getPartition()) &&
            (filter.getOffset() == null || filter.getOffset() == original.getOffset());
    }

    private Properties consumerProperties(String replayId) {
        Properties config = new Properties();
        config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, properties.getIndexer().getBootstrapServers());
        config.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        config.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        config.put(ConsumerConfig.GROUP_ID_CONFIG, "material-search-index-dlq-replay-" + replayId);
        config.put(ConsumerConfig.CLIENT_ID_CONFIG, "material-search-index-dlq-replay");
        config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        return config;
    }

    private static boolean isBlank(String value) { return value == null || value.trim().isEmpty(); }
}
