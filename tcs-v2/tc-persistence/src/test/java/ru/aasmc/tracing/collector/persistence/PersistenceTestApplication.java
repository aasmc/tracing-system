package ru.aasmc.tracing.collector.persistence;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import ru.aasmc.tracing.testinfra.RoleSwitchingDataSource;
import ru.aasmc.tracing.testinfra.TcContainers;

/**
 * Контекст приложения тестов персистентности: datasource и бины репозиториев. Datasource входит под
 * суперпользователем контейнера — для {@code SET ROLE} членство не нужно — и принимает роль {@link TestRoles}
 * при каждой выдаче соединения, поэтому один контекст проверяет боевую модель прав: записи под
 * {@code tc_ingester}, чтения под {@code tc_query}.
 */
@SpringBootApplication
public class PersistenceTestApplication {

    @Bean
    JdbcTraceReader ordinaryTraceReader(NamedParameterJdbcTemplate jdbc) {
        return new JdbcTraceReader(jdbc);
    }

    @Bean
    JdbcTraceSummaryRepository ordinaryTraceSummaryRepository(NamedParameterJdbcTemplate jdbc) {
        return new JdbcTraceSummaryRepository(jdbc);
    }

    @Bean
    JdbcTraceAttributeLinks ordinaryTraceAttributeLinks(NamedParameterJdbcTemplate jdbc) {
        return new JdbcTraceAttributeLinks(jdbc);
    }

    @Bean(destroyMethod = "")
    DataSource dataSource() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(TcContainers.postgres().getJdbcUrl());
        config.setUsername(TcContainers.postgres().getUsername());
        config.setPassword(TcContainers.postgres().getPassword());
        config.setMaximumPoolSize(4);
        config.setPoolName("tc-persistence-it");
        // каждое соединение TCS работает в UTC; опция JDBC URL не побеждает зону JVM по умолчанию
        config.setConnectionInitSql("SET TIME ZONE 'UTC'");
        return new RoleSwitchingDataSource(new HikariDataSource(config));
    }
}
