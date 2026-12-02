package ru.aasmc.tracing.collector.ingest;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** Точка входа {@code tc-ingester} (читает otlp-traces и записывает трейсы в PostgreSQL). */
@SpringBootApplication
@ConfigurationPropertiesScan
public class IngesterApplication {

    public static void main(String[] args) {
        SpringApplication.run(IngesterApplication.class, args);
    }
}
