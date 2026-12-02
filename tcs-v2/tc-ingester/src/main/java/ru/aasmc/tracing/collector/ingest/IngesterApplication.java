package ru.aasmc.tracing.collector.ingest;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Точка входа {@code tc-ingester} (читает otlp-traces и записывает трейсы в PostgreSQL). */
@SpringBootApplication
public class IngesterApplication {

    public static void main(String[] args) {
        SpringApplication.run(IngesterApplication.class, args);
    }
}
