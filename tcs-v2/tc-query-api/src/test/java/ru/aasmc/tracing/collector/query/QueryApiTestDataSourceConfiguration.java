package ru.aasmc.tracing.collector.query;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import ru.aasmc.tracing.collector.persistence.JdbcPartitionRepository;
import ru.aasmc.tracing.collector.persistence.JdbcSpanBatchWriter;
import ru.aasmc.tracing.testinfra.RoleSwitchingDataSource;
import ru.aasmc.tracing.testinfra.TcContainers;

/**
 * Datasource тестов модуля: входит суперпользователем контейнера — для {@code SET ROLE} членство не нужно — и
 * принимает роль {@code TestRoles} текущего потока на каждом выданном соединении, поэтому тесты идут под
 * боевыми ролями: фикстуры пишут под {@code tc_ingester}, чтения сервисов — под {@code tc_query}. Пишущие
 * адаптеры нужны только фикстурам, поэтому регистрируются здесь, а не в боевой конфигурации.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import({JdbcSpanBatchWriter.class, JdbcPartitionRepository.class})
class QueryApiTestDataSourceConfiguration {

    @Bean(destroyMethod = "")
    DataSource dataSource() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(TcContainers.postgres().getJdbcUrl());
        config.setUsername(TcContainers.postgres().getUsername());
        config.setPassword(TcContainers.postgres().getPassword());
        config.setMaximumPoolSize(4);
        config.setPoolName("tc-query-api-it");
        // каждое соединение TCS работает в UTC; опция JDBC URL не побеждает зону JVM по умолчанию
        config.setConnectionInitSql("SET TIME ZONE 'UTC'");
        return new RoleSwitchingDataSource(new HikariDataSource(config));
    }
}
