package ru.aasmc.tracing.collector.ingest;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;

/** Вариант {@link TcIntegrationTest} для этого модуля: каждый тестовый класс {@code tc-ingester} использует его. */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@TcIntegrationTest
public @interface IngesterIT {}
