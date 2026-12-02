package ru.aasmc.tracing.collector.query;

import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;

/**
 * Точка входа {@code tc-query-api} (API поиска и чтения трейсов, только чтение). JDBC-адаптеры персистентности
 * регистрирует {@link PersistenceAdaptersConfiguration}.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class QueryApiApplication {

    public static void main(String[] args) {
        SpringApplication.run(QueryApiApplication.class, args);
    }

    /** Время читается только из этого бина; тесты заменяют его управляемыми часами. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
