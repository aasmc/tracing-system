package ru.aasmc.tracing.collector.migrator;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistrar;
import ru.aasmc.tracing.testinfra.LiquibaseMigrations;
import ru.aasmc.tracing.testinfra.TcContainers;
import ru.aasmc.tracing.testinfra.TcContainersConfiguration;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;

/**
 * Вариант {@link TcIntegrationTest} для модуля миграций. Мигратор входит как {@code tc_migrator}, как в продакшне,
 * поэтому сервисное подключение PostgreSQL (суперпользователь контейнера) отключено, а источник данных регистрируется
 * здесь; всё остальное берётся из настоящего {@code application.yaml} модуля.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@TcIntegrationTest(properties = TcContainersConfiguration.POSTGRES_SERVICE_CONNECTION_PROPERTY + "=false")
@Import(MigratorIT.MigratorDataSource.class)
public @interface MigratorIT {

    @TestConfiguration(proxyBeanMethods = false)
    class MigratorDataSource {

        @Bean
        DynamicPropertyRegistrar migratorDataSourceProperties() {
            return registry -> {
                registry.add(
                        "spring.datasource.url", () -> TcContainers.postgres().getJdbcUrl());
                registry.add("spring.datasource.username", () -> LiquibaseMigrations.MIGRATOR_USER);
                registry.add(
                        "spring.datasource.password",
                        () -> LiquibaseMigrations.passwordOf(LiquibaseMigrations.MIGRATOR_USER));
            };
        }
    }
}
