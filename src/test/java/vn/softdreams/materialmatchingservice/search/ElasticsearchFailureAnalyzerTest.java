package vn.softdreams.materialmatchingservice.search;

import static org.assertj.core.api.Assertions.assertThat;

import org.apache.http.ConnectionClosedException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.context.ApplicationContextException;
import org.springframework.mock.env.MockEnvironment;

class ElasticsearchFailureAnalyzerTest {

    @Test
    void explainsUnreachableElasticsearch() {
        ElasticsearchFailureAnalyzer analyzer = new ElasticsearchFailureAnalyzer();
        analyzer.setEnvironment(new MockEnvironment().withProperty("material-matching.search.endpoint", "http://es:9200"));
        ElasticsearchOperationException cause = new ElasticsearchOperationException(
            "Elasticsearch HEAD /material-goods-v1 failed", 0, new ConnectionClosedException("Connection is closed"));

        FailureAnalysis analysis = analyzer.analyze(new ApplicationContextException("Failed to start bean", cause));

        assertThat(analysis).isNotNull();
        assertThat(analysis.getDescription())
            .contains("HEAD /material-goods-v1 failed", "http://es:9200", "(no response)", "ConnectionClosedException");
        assertThat(analysis.getAction()).contains("not reachable", "curl http://es:9200");
    }

    @Test
    void explainsAuthenticationFailure() {
        ElasticsearchFailureAnalyzer analyzer = new ElasticsearchFailureAnalyzer();
        FailureAnalysis analysis = analyzer.analyze(new ElasticsearchOperationException("Elasticsearch HEAD /x failed", 401));

        assertThat(analysis.getDescription()).contains("401", "http://localhost:9200");
        assertThat(analysis.getAction()).contains("credentials");
    }
}
