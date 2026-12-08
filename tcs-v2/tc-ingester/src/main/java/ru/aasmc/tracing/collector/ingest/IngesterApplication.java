package ru.aasmc.tracing.collector.ingest;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.annotation.Import;
import ru.aasmc.tracing.collector.opensearch.OpenSearchClientConfiguration;

/** Точка входа {@code tc-ingester}: ordinary, important и work queue хранятся в OpenSearch без JDBC. */
@SpringBootApplication(exclude = DataSourceAutoConfiguration.class)
@ConfigurationPropertiesScan
@Import(OpenSearchClientConfiguration.class)
public class IngesterApplication {

    public static void main(String[] args) {
        SpringApplication.run(IngesterApplication.class, args);
    }
}
