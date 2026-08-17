package vn.softdreams.materialmatchingservice.config;

import java.sql.Connection;
import java.sql.Statement;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Phase 0 sanity check: pings each of the 4 group datasources with "SELECT 1" on startup and
 * logs the result. Talks to the raw per-group beans directly (not the routing "dataSource"
 * bean), since MaterialMatchingDataSourceContextHolder has no routing key set outside a gRPC
 * call. Remove once real repository queries exercise these connections instead.
 */
@Component
public class DataSourceConnectivitySmokeTest implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DataSourceConnectivitySmokeTest.class);

    private final DataSource dataSource133Group1;
    private final DataSource dataSource133Group2;
    private final DataSource dataSource200Group1;
    private final DataSource dataSource200Group2;

    public DataSourceConnectivitySmokeTest(
        @Qualifier("dataSource133Group1") DataSource dataSource133Group1,
        @Qualifier("dataSource133Group2") DataSource dataSource133Group2,
        @Qualifier("dataSource200Group1") DataSource dataSource200Group1,
        @Qualifier("dataSource200Group2") DataSource dataSource200Group2
    ) {
        this.dataSource133Group1 = dataSource133Group1;
        this.dataSource133Group2 = dataSource133Group2;
        this.dataSource200Group1 = dataSource200Group1;
        this.dataSource200Group2 = dataSource200Group2;
    }

    @Override
    public void run(org.springframework.boot.ApplicationArguments args) {
        ping("133_1", dataSource133Group1);
        ping("133_2", dataSource133Group2);
        ping("200_1", dataSource200Group1);
        ping("200_2", dataSource200Group2);
    }

    private void ping(String routingKey, DataSource dataSource) {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("SELECT 1");
            log.info("[DB smoke test] routingKey={} -> OK ({})", routingKey, connection.getMetaData().getURL());
        } catch (Exception e) {
            log.error("[DB smoke test] routingKey={} -> FAILED: {}", routingKey, e.getMessage());
        }
    }
}
