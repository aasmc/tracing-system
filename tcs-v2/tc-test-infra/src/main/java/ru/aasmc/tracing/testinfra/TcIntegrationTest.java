package ru.aasmc.tracing.testinfra;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.AliasFor;
import org.springframework.test.context.ActiveProfiles;

/**
 * Единственный способ написать интеграционный тест TCS: полный Spring Boot контекст модуля, контейнеры на всю JVM,
 * WireMock и управляемые часы, профиль {@code it}.
 *
 * <p>Каждый модуль определяет свой вариант, добавляющий импорты, специфичные для модуля, например
 *
 * <pre>{@code
 * @TcIntegrationTest
 * @Import(IngesterTestConfiguration.class)
 * public @interface IngesterIT {}
 * }</pre>
 *
 * Все тестовые классы модуля используют один этот вариант, поэтому кэш контекстов Spring запускает контекст один
 * раз на JVM.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@SpringBootTest
@Import({TcContainersConfiguration.class, TcWireMockConfiguration.class, ClockTestConfiguration.class})
@ActiveProfiles("it")
public @interface TcIntegrationTest {

    /** {@code RANDOM_PORT} для веб-модуля {@code tc-query-api}. */
    @AliasFor(annotation = SpringBootTest.class, attribute = "webEnvironment")
    SpringBootTest.WebEnvironment webEnvironment() default SpringBootTest.WebEnvironment.MOCK;

    /** Дополнительные свойства; предпочитайте {@code application-it.yaml} модуля. */
    @AliasFor(annotation = SpringBootTest.class, attribute = "properties")
    String[] properties() default {};
}
