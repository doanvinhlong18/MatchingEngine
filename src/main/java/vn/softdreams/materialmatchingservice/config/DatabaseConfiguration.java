package vn.softdreams.materialmatchingservice.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.util.HashMap;
import java.util.Map;
import javax.persistence.EntityManagerFactory;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.orm.jpa.EntityManagerFactoryBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import vn.softdreams.materialmatchingservice.config.multirouting.MaterialMatchingRoutingDataSource;

/**
 * Wires the 4 SQL Server datasources that physically hold MaterialGoods (the same
 * EB99_GR1 / EB99_GR2 databases dbtservice's own primary/legacy DataSourceRouting points
 * at - see material-goods-matching-plan.md mục 0). Unlike dbtservice, there is no local
 * "routing" lookup datasource here: the caller (dbtservice) already knows which group a
 * company belongs to and passes it straight through as gRPC metadata - see
 * vn.softdreams.materialmatchingservice.grpc.GrpcRoutingInterceptor.
 */
@Configuration
@EnableJpaRepositories(basePackages = "vn.softdreams.materialmatchingservice.repository")
@EnableTransactionManagement
public class DatabaseConfiguration {

    @Autowired
    private Environment env;

    @Primary
    @Bean(name = "dataSource")
    public DataSource dataSource() {
        Map<Object, Object> targetDataSources = new HashMap<>();
        targetDataSources.put("133_1", group133_1DataSource());
        targetDataSources.put("133_2", group133_2DataSource());
        targetDataSources.put("200_1", group200_1DataSource());
        targetDataSources.put("200_2", group200_2DataSource());

        MaterialMatchingRoutingDataSource routingDataSource = new MaterialMatchingRoutingDataSource();
        routingDataSource.setTargetDataSources(targetDataSources);
        // Deliberately no default target: a call that omits/mis-sends the routing key is a
        // caller bug and must fail fast instead of silently querying the wrong group's DB.
        routingDataSource.afterPropertiesSet();
        return routingDataSource;
    }

    private DataSource buildHikariDataSource(String propertyPrefix, int leakDetectionThresholdMs) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(env.getProperty(propertyPrefix + ".url"));
        config.setUsername(env.getProperty(propertyPrefix + ".username"));
        config.setPassword(env.getProperty(propertyPrefix + ".password"));
        config.setAutoCommit(env.getProperty(propertyPrefix + ".hikari.auto-commit", Boolean.class, false));
        config.setMaximumPoolSize(env.getProperty(propertyPrefix + ".hikari.maximumPoolSize", Integer.class, 10));
        config.setMaxLifetime(env.getProperty(propertyPrefix + ".hikari.maxLifetime", Long.class, 120000L));
        config.setConnectionTimeout(env.getProperty(propertyPrefix + ".hikari.connectionTimeout", Long.class, 45000L));
        config.setKeepaliveTime(env.getProperty(propertyPrefix + ".hikari.keepaliveTime", Long.class, 60000L));
        config.setAllowPoolSuspension(false);
        config.setPoolName(env.getProperty(propertyPrefix + ".poolName"));
        config.setLeakDetectionThreshold(leakDetectionThresholdMs);
        return new HikariDataSource(config);
    }

    @Bean(name = "dataSource133Group1", destroyMethod = "close")
    public DataSource group133_1DataSource() {
        return buildHikariDataSource("spring.datasource133Group1", 120000);
    }

    @Bean(name = "dataSource133Group2", destroyMethod = "close")
    public DataSource group133_2DataSource() {
        return buildHikariDataSource("spring.datasource133Group2", 120000);
    }

    @Bean(name = "dataSource200Group1", destroyMethod = "close")
    public DataSource group200_1DataSource() {
        return buildHikariDataSource("spring.datasource200Group1", 180000);
    }

    @Bean(name = "dataSource200Group2", destroyMethod = "close")
    public DataSource group200_2DataSource() {
        return buildHikariDataSource("spring.datasource200Group2", 180000);
    }

    @Primary
    @Bean(name = "jdbcTemplate")
    public JdbcTemplate jdbcTemplate(@Qualifier("dataSource") DataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }

    @Primary
    @Bean(name = "namedJdbcTemplate")
    public NamedParameterJdbcTemplate namedParameterJdbcTemplate(@Qualifier("dataSource") DataSource dataSource) {
        return new NamedParameterJdbcTemplate(dataSource);
    }

    @Primary
    @Bean(name = "entityManagerFactory")
    public LocalContainerEntityManagerFactoryBean entityManagerFactory(
        EntityManagerFactoryBuilder builder,
        @Qualifier("dataSource") DataSource dataSource
    ) {
        return builder
            .dataSource(dataSource)
            .packages("core.eb.model.domain", "vn.softdreams.materialmatchingservice.domain")
            .persistenceUnit("materialMatchingPU")
            .build();
    }

    @Primary
    @Bean(name = "transactionManager")
    public PlatformTransactionManager transactionManager(@Qualifier("entityManagerFactory") EntityManagerFactory entityManagerFactory) {
        return new JpaTransactionManager(entityManagerFactory);
    }
}
