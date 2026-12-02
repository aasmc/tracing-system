package ru.aasmc.tracing.testinfra;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Заменяет продакшн-бин {@code Clock} на {@link MutableClock}, чтобы тесты управляли временем. Бин имеет тип
 * {@code java.time.Clock}, поэтому он внедряется везде, где продакшн-код запрашивает {@code Clock}.
 */
@TestConfiguration(proxyBeanMethods = false)
public class ClockTestConfiguration {

    @Bean
    @Primary
    MutableClock mutableClock() {
        return MutableClock.startingNow();
    }
}
