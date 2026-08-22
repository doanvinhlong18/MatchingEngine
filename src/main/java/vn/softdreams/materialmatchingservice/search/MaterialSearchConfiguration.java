package vn.softdreams.materialmatchingservice.search;

import java.io.IOException;
import java.util.Properties;
import org.apache.http.HttpHost;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.elasticsearch.client.RestClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(MaterialSearchProperties.class)
public class MaterialSearchConfiguration {
    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = "material-matching.search", name = "enabled", havingValue = "true")
    public RestClient materialSearchRestClient(MaterialSearchProperties properties) throws IOException {
        return RestClient.builder(HttpHost.create(properties.getEndpoint()))
            .setRequestConfigCallback(builder -> builder
                .setConnectTimeout(Math.toIntExact(properties.getConnectTimeout().toMillis()))
                .setSocketTimeout(Math.toIntExact(properties.getSocketTimeout().toMillis())))
            .build();
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = "material-matching.search.indexer", name = "enabled", havingValue = "true")
    public KafkaProducer<String, String> materialSearchKafkaProducer(MaterialSearchProperties properties) {
        Properties config = new Properties();
        config.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, properties.getIndexer().getBootstrapServers());
        config.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        config.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        config.put(ProducerConfig.ACKS_CONFIG, "all");
        config.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
        config.put(ProducerConfig.MAX_IN_FLIGHT_REQUESTS_PER_CONNECTION, 5);
        config.put(ProducerConfig.CLIENT_ID_CONFIG, "material-search-indexer-v1");
        return new KafkaProducer<>(config);
    }
}
