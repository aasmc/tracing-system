package ru.aasmc.tracing.collector.query;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.AliasFor;
import org.springframework.test.context.ContextConfiguration;
import ru.aasmc.tracing.testinfra.OpenSearchTestContextInitializer;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;

/**
 * Вариант {@link TcIntegrationTest} для этого модуля: каждый тестовый класс {@code tc-query-api} использует его.
 * Сервисное подключение суперпользователя выключено в {@code application-it.yaml}:
 * {@link QueryApiTestDataSourceConfiguration} регистрирует datasource сам, чтобы тесты шли под настоящими
 * ролями (см. {@code TestRoles}).
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@TcIntegrationTest
@ContextConfiguration(initializers = OpenSearchTestContextInitializer.class)
@Import({QueryApiTestDataSourceConfiguration.class, QueryApiSecurityTestConfiguration.class})
@ExtendWith(OpenSearchFixtureCleanupExtension.class)
public @interface QueryApiIT {

    /** Свойства на один тестовый класс, например свой лимит спанов; см. {@link TcIntegrationTest#properties()}. */
    @AliasFor(annotation = TcIntegrationTest.class, attribute = "properties")
    String[] properties() default {};

    /** {@code RANDOM_PORT} для тестов, ходящих в REST API по настоящему HTTP; см. {@link TcIntegrationTest#webEnvironment()}. */
    @AliasFor(annotation = TcIntegrationTest.class, attribute = "webEnvironment")
    SpringBootTest.WebEnvironment webEnvironment() default SpringBootTest.WebEnvironment.MOCK;
}
