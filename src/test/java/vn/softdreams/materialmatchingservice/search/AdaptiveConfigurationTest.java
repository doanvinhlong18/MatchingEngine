package vn.softdreams.materialmatchingservice.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.context.annotation.Configuration;
import vn.softdreams.materialmatchingservice.query.AttributeExtractor;

class AdaptiveConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withUserConfiguration(Config.class, ConfidenceGate.class, AdaptiveMaterialSearchService.class, PythonJointMatcherClient.class)
        .withBean(ObjectMapper.class, ObjectMapper::new)
        .withBean(SimpleMeterRegistry.class, SimpleMeterRegistry::new)
        .withBean(HybridMaterialSearchService.class, () -> mock(HybridMaterialSearchService.class))
        .withBean(ElasticsearchMaterialStore.class, () -> mock(ElasticsearchMaterialStore.class))
        .withBean(MaterialAttributeValidator.class, () -> new MaterialAttributeValidator(new AttributeExtractor(), new MaterialSearchProperties()))
        .withPropertyValues("material-matching.search.enabled=true", "material-matching.search.mode=ADAPTIVE",
            "material-matching.search.embedding.enabled=true", "material-matching.search.attributes.enabled=true",
            "material-matching.search.reranker.enabled=false", "material-matching.search.joint-matcher.enabled=true");

    @Test void bindsAdaptiveAndJointConfigurationWithoutGte() {
        runner.run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(JointMatcherClient.class).hasSingleBean(AdaptiveMaterialSearchService.class);
            MaterialSearchProperties properties = context.getBean(MaterialSearchProperties.class);
            assertThat(properties.getMode()).isEqualTo(MaterialSearchProperties.Mode.ADAPTIVE);
            assertThat(properties.getJointMatcher().getConcurrency()).isEqualTo(1);
            assertThat(properties.getReranker().isEnabled()).isFalse();
        });
    }
    @Test void devProfileLoadsAdaptiveWithoutApplyingSyntheticGateToBusinessCatalogs() {
        new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(Config.class)
            .withPropertyValues("spring.profiles.active=dev")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getEnvironment().getActiveProfiles()).contains("dev", "adaptive");
                MaterialSearchProperties bound = context.getBean(MaterialSearchProperties.class);
                assertThat(bound.getMode()).isEqualTo(MaterialSearchProperties.Mode.ADAPTIVE);
                assertThat(bound.getJointMatcher().isEnabled()).isTrue();
                assertThat(bound.getReranker().isEnabled()).isFalse();
                assertThat(bound.getAdaptive().getGatePolicyFile()).isEmpty();
                assertThat(bound.getAdaptive().isHistoryLogEnabled()).isFalse();
                assertThat(bound.getAdaptive().isModelCodeRetrievalEnabled()).isFalse();
                assertThat(bound.getAdaptive().isRequireRetrievalEvidence()).isFalse();
                assertThat(bound.getAdaptive().isRejectUnsafeModelFallback()).isFalse();
                assertThat(bound.getJointMatcher().getRequestTimeout()).isEqualTo(java.time.Duration.ofSeconds(10));
            });
    }
    @Test void missingAdaptiveDependencyFailsAtStartup() {
        runner.withPropertyValues("material-matching.search.embedding.enabled=false").run(context -> assertThat(context).hasFailed());
    }
    @Test void thesisProfileLoadsPackagedEntropyPolicyAndCpuSettings() {
        new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(Config.class, ConfidenceGate.class)
            .withBean(ObjectMapper.class, ObjectMapper::new)
            .withPropertyValues("spring.profiles.active=dev,do-an")
            .run(context -> {
                assertThat(context).hasNotFailed();
                MaterialSearchProperties bound = context.getBean(MaterialSearchProperties.class);
                assertThat(bound.getMode()).isEqualTo(MaterialSearchProperties.Mode.ADAPTIVE);
                assertThat(bound.getEmbedding().getProvider()).isEqualTo("local-onnx");
                assertThat(bound.getAdaptive().isHistoryLogEnabled()).isTrue();
                assertThat(bound.getAdaptive().isModelCodeRetrievalEnabled()).isTrue();
                assertThat(bound.getAdaptive().isRequireRetrievalEvidence()).isTrue();
                assertThat(bound.getAdaptive().isRejectUnsafeModelFallback()).isTrue();
                assertThat(bound.getAdaptive().getGatePolicyFile())
                    .isEqualTo("classpath:config/adaptive/gate-entropy-synthetic-dev.v2.json");
                assertThat(bound.getJointMatcher().getConcurrency()).isEqualTo(4);
                assertThat(bound.getJointMatcher().getBatchSize()).isEqualTo(5);
                assertThat(bound.getJointMatcher().getRequestTimeout()).isEqualTo(java.time.Duration.ofSeconds(30));
                assertThat(bound.getReranker().isEnabled()).isFalse();
                assertThat(context.getBean(ConfidenceGate.class).getPolicyVersion())
                    .isEqualTo("dev-entropy-a001cd310d4f.v2+identity-guard.v2");
            });
    }
    @Test void frozenEntropyPolicyLoadsInAdaptiveConfiguration() {
        runner.withPropertyValues("material-matching.search.adaptive.gate-policy-file=config/adaptive/gate-entropy-synthetic-dev.v2.json")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(ConfidenceGate.class).getPolicyVersion()).startsWith("dev-entropy-");
            });
    }
    @Configuration
    @EnableConfigurationProperties(MaterialSearchProperties.class)
    static class Config {}
}
