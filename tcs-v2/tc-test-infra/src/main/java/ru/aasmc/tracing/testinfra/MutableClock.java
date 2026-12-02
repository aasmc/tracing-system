package ru.aasmc.tracing.testinfra;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Objects;

/**
 * {@link Clock}, который тесты устанавливают и продвигают. Продакшн-код читает время только из бина
 * {@code Clock}; {@link ClockTestConfiguration} заменяет его этим. Потокобезопасен. Всегда UTC, как и система.
 */
public final class MutableClock extends Clock {

    private volatile Instant instant;

    public MutableClock(Instant initial) {
        this.instant = Objects.requireNonNull(initial, "initial");
    }

    /** Часы, замороженные на текущем системном времени. */
    public static MutableClock startingNow() {
        return new MutableClock(Instant.now());
    }

    public void setInstant(Instant newInstant) {
        this.instant = Objects.requireNonNull(newInstant, "newInstant");
    }

    public synchronized Instant advance(Duration duration) {
        instant = instant.plus(Objects.requireNonNull(duration, "duration"));
        return instant;
    }

    /** Обратно к текущему системному времени; для {@code @BeforeEach} тестов, которые двигают часы. */
    public void reset() {
        setInstant(Instant.now());
    }

    @Override
    public Instant instant() {
        return instant;
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        if (ZoneOffset.UTC.equals(zone)) {
            return this;
        }
        throw new UnsupportedOperationException("TCS works in UTC only");
    }
}
