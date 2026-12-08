package ru.aasmc.tracing.testinfra.it;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
import ru.aasmc.tracing.collector.opensearch.OpenSearchClientConfiguration;

/** Минимальное приложение для проверки singleton OpenSearch и probe в test-jar модуля. */
@SpringBootApplication
@Import(OpenSearchClientConfiguration.class)
public class OpenSearchTestApplication {}
