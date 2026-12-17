package vn.softdreams.materialmatchingservice.search;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.apache.http.Header;
import org.apache.http.HttpHeaders;
import java.util.Properties;
import org.apache.http.HttpHost;
import org.apache.http.auth.AuthScope;
import org.apache.http.auth.UsernamePasswordCredentials;
import org.apache.http.client.CredentialsProvider;
import org.apache.http.impl.client.BasicCredentialsProvider;
import org.apache.http.message.BasicHeader;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.elasticsearch.client.RestClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

@Configuration
@EnableConfigurationProperties(MaterialSearchProperties.class)
public class MaterialSearchConfiguration {
    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = "material-matching.search", name = "enabled", havingValue = "true")
    public RestClient materialSearchRestClient(MaterialSearchProperties properties) throws IOException {
        HttpHost host = HttpHost.create(properties.getEndpoint());
        org.elasticsearch.client.RestClientBuilder builder = RestClient.builder(host)
            .setRequestConfigCallback(requestBuilder -> requestBuilder
                .setConnectTimeout(Math.toIntExact(properties.getConnectTimeout().toMillis()))
                .setSocketTimeout(Math.toIntExact(properties.getSocketTimeout().toMillis())));

        if (StringUtils.hasText(properties.getApiKey())) {
            builder.setDefaultHeaders(new Header[] {
                new BasicHeader(HttpHeaders.AUTHORIZATION, "ApiKey " + properties.getApiKey().trim())
            });
        }
        CredentialsProvider credentials = null;
        if (!StringUtils.hasText(properties.getApiKey()) && StringUtils.hasText(properties.getUsername())) {
            credentials = new BasicCredentialsProvider();
            credentials.setCredentials(AuthScope.ANY,
                new UsernamePasswordCredentials(properties.getUsername(), properties.getPassword()));
        }
        SSLContext sslContext = null;
        if (StringUtils.hasText(properties.getCaCertificate())) {
            if (!"https".equalsIgnoreCase(host.getSchemeName())) {
                throw new IllegalStateException(
                    "material-matching.search.ca-certificate is set but the endpoint is not https: " + properties.getEndpoint());
            }
            sslContext = sslContextTrusting(Paths.get(properties.getCaCertificate()));
        }
        if (credentials != null || sslContext != null) {
            CredentialsProvider finalCredentials = credentials;
            SSLContext finalSslContext = sslContext;
            builder.setHttpClientConfigCallback(client -> {
                if (finalCredentials != null) {
                    client.setDefaultCredentialsProvider(finalCredentials);
                }
                if (finalSslContext != null) {
                    client.setSSLContext(finalSslContext);
                }
                return client;
            });
        }
        return builder.build();
    }

    /** Trusts only the CA certificates in a PEM file for a private HTTPS Elasticsearch endpoint. */
    static SSLContext sslContextTrusting(Path caCertificate) throws IOException {
        try (InputStream input = Files.newInputStream(caCertificate)) {
            KeyStore trustStore = KeyStore.getInstance(KeyStore.getDefaultType());
            trustStore.load(null, null);
            int index = 0;
            for (Certificate certificate : CertificateFactory.getInstance("X.509").generateCertificates(input)) {
                trustStore.setCertificateEntry("material-search-ca-" + index++, certificate);
            }
            if (index == 0) {
                throw new IOException("No certificate found in " + caCertificate);
            }
            TrustManagerFactory trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trustManagers.init(trustStore);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, trustManagers.getTrustManagers(), null);
            return context;
        } catch (GeneralSecurityException e) {
            throw new IOException("Cannot load Elasticsearch CA certificate " + caCertificate, e);
        }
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
