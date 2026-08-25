package vn.softdreams.materialmatchingservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import vn.softdreams.materialmatchingservice.cdc.CdcKafkaPublisher;
import vn.softdreams.materialmatchingservice.cdc.CdcNormalizerProperties;
import vn.softdreams.materialmatchingservice.search.MaterialSearchIndexerPublisher;
import vn.softdreams.materialmatchingservice.search.MaterialSearchProperties;

class KafkaPublisherQualifierTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withPropertyValues(
            "material-matching.cdc.normalizer.enabled=true",
            "material-matching.search.indexer.enabled=true"
        )
        .withUserConfiguration(TestConfiguration.class);

    @Test
    void wiresEachPublisherToItsNamedProducerWhenBothPipelinesAreEnabled() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(CdcKafkaPublisher.class);
            assertThat(context).hasSingleBean(MaterialSearchIndexerPublisher.class);
        });
    }

    @Configuration
    @Import({CdcKafkaPublisher.class, MaterialSearchIndexerPublisher.class})
    @EnableConfigurationProperties({CdcNormalizerProperties.class, MaterialSearchProperties.class})
    static class TestConfiguration {
        @Bean("cdcKafkaProducer")
        KafkaProducer<String, String> cdcKafkaProducer() {
            return mock(KafkaProducer.class);
        }

        @Bean("materialSearchKafkaProducer")
        KafkaProducer<String, String> materialSearchKafkaProducer() {
            return mock(KafkaProducer.class);
        }

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }
    }
}
