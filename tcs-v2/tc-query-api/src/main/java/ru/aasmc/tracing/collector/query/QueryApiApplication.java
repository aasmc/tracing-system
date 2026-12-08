package ru.aasmc.tracing.collector.query;

import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;
import ru.aasmc.tracing.collector.opensearch.OpenSearchClientConfiguration;

/**
 * Точка входа {@code tc-query-api}: чтение трейсов, поиск, настройки аналитики и правил важности в OpenSearch.
 * JDBC fixtures прежних контрактных тестов регистрируют собственный DataSource явно, production его не создаёт.
 */
@SpringBootApplication(exclude = DataSourceAutoConfiguration.class)
@EnableScheduling
@ConfigurationPropertiesScan
@Import({OpenSearchClientConfiguration.class, OpenSearchAdaptersConfiguration.class})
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
