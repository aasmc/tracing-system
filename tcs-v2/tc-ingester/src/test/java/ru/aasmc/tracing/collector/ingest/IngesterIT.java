package ru.aasmc.tracing.collector.ingest;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import ru.aasmc.tracing.testinfra.OpenSearchTestContextInitializer;
import ru.aasmc.tracing.testinfra.TcContainersConfiguration;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;

/**
 * Вариант {@link TcIntegrationTest} для этого модуля: каждый тестовый класс {@code tc-ingester} использует его.
 * Сервисное подключение суперпользователя выключено: {@link IngesterTestConfiguration} регистрирует datasource
 * сам, чтобы тесты шли под настоящими ролями (см. {@code TestRoles}).
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@TcIntegrationTest(properties = TcContainersConfiguration.POSTGRES_SERVICE_CONNECTION_PROPERTY + "=false")
@ContextConfiguration(initializers = OpenSearchTestContextInitializer.class)
@Import(IngesterTestConfiguration.class)
public @interface IngesterIT {}
