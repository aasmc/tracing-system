package ru.aasmc.tracing.collector.persistence;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import ru.aasmc.tracing.testinfra.TcContainersConfiguration;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;

/**
 * Модульный вариант {@link TcIntegrationTest}: полный контекст персистентности против JVM-общего PostgreSQL.
 * Сервисное подключение суперпользователя выключено: {@link PersistenceTestApplication} регистрирует datasource
 * сам, чтобы тесты шли под настоящими ролями (см. {@link TestRoles}).
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@TcIntegrationTest(properties = TcContainersConfiguration.POSTGRES_SERVICE_CONNECTION_PROPERTY + "=false")
public @interface PersistenceIT {}
