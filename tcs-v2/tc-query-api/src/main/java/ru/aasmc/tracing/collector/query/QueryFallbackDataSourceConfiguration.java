package ru.aasmc.tracing.collector.query;

import com.zaxxer.hikari.HikariDataSource;
import java.time.Clock;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * Отказоустойчивое подключение чтений: основной {@code spring.datasource} — реплика, а
 * {@code tcs.query.fallback-datasource} — primary, куда чтения уходят при недоступности реплики
 * ({@link ReplicaFirstDataSource}). Без настроенного fallback работает одиночный datasource автоконфигурации.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty("tcs.query.fallback-datasource.url")
class QueryFallbackDataSourceConfiguration {

    @Bean
    @ConfigurationProperties("spring.datasource")
    DataSourceProperties replicaDataSourceProperties() {
        return new DataSourceProperties();
    }

    @Bean
    @ConfigurationProperties("tcs.query.fallback-datasource")
    DataSourceProperties primaryDataSourceProperties() {
        return new DataSourceProperties();
    }

    @Bean(destroyMethod = "")
    @ConfigurationProperties("spring.datasource.hikari")
    HikariDataSource replicaDataSource(DataSourceProperties replicaDataSourceProperties) {
        return pool(replicaDataSourceProperties, "tc-query-replica");
    }

    @Bean(destroyMethod = "")
    @ConfigurationProperties("tcs.query.fallback-datasource.hikari")
    HikariDataSource primaryDataSource(DataSourceProperties primaryDataSourceProperties) {
        return pool(primaryDataSourceProperties, "tc-query-primary");
    }

    /**
     * Маршрутизатор — единственный кандидат для инфраструктуры JDBC ({@code @Primary}, иначе три бина
     * {@code DataSource} в контексте не дадут создать {@code JdbcTemplate}); пулы закрывает он, поэтому у самих
     * бинов пулов метод уничтожения отключён.
     */
    @Bean(destroyMethod = "close")
    @Primary
    DataSource dataSource(
            HikariDataSource replicaDataSource,
            HikariDataSource primaryDataSource,
            QueryProperties properties,
            Clock clock) {
        return new ReplicaFirstDataSource(
                replicaDataSource, primaryDataSource, properties.fallbackHealthCacheTtl(), clock);
    }

    private static HikariDataSource pool(DataSourceProperties properties, String poolName) {
        HikariDataSource dataSource = properties
                .initializeDataSourceBuilder()
                .type(HikariDataSource.class)
                .build();
        dataSource.setPoolName(poolName);
        // каждое соединение TCS работает в UTC; опция JDBC URL не побеждает зону JVM по умолчанию
        dataSource.setConnectionInitSql("SET TIME ZONE 'UTC'");
        return dataSource;
    }
}
