package ru.aasmc.tracing.testinfra.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.client.RestTestClient;
import ru.aasmc.tracing.testinfra.MutableClock;

/** Тестовые часы управляют продакшн-кодом; тесты полного контекста с вебом вызывают его через {@link RestTestClient}. */
@InfraIT
class MutableClockIT {

    private final Clock clock;
    private final MutableClock mutableClock;
    private final RestTestClient client;

    MutableClockIT(Clock clock, MutableClock mutableClock, RestTestClient client) {
        this.clock = clock;
        this.mutableClock = mutableClock;
        this.client = client;
    }

    @AfterEach
    void resetClock() {
        mutableClock.reset();
    }

    @Test
    @DisplayName("бин Clock контекста — изменяемые тестовые часы в UTC")
    void given_context_when_injectingClock_then_mutableClock() {
        assertThat(clock).isSameAs(mutableClock);
        assertThat(clock.getZone().getId()).isEqualTo("Z");
    }

    @Test
    @DisplayName("установка и продвижение часов меняет то, что видит боевой код, через настоящий HTTP")
    void given_clockSetAndAdvanced_when_endpointReadsClock_then_seesTestTime() {
        Instant t0 = Instant.parse("2026-11-21T23:59:59Z");
        mutableClock.setInstant(t0);
        mutableClock.advance(Duration.ofSeconds(2));

        client.get()
                .uri("/test/clock")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .isEqualTo("2026-11-22T00:00:01Z");
    }
}
