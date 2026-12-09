package ru.aasmc.tracing.collector.ingest;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import ru.aasmc.tracing.testinfra.OpenSearchTestContextInitializer;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;

/**
 * Вариант {@link TcIntegrationTest} для этого модуля: каждый тестовый класс {@code tc-ingester} использует его.
 * {@link IngesterTestConfiguration} заменяет только исходящую DLQ записывающим двойником.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@TcIntegrationTest
@ContextConfiguration(initializers = OpenSearchTestContextInitializer.class)
@Import(IngesterTestConfiguration.class)
public @interface IngesterIT {}
