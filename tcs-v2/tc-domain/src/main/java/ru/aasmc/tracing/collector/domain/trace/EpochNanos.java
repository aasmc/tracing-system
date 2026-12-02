package ru.aasmc.tracing.collector.domain.trace;

import static ru.aasmc.tracing.collector.domain.DomainViolationException.require;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import ru.aasmc.tracing.collector.domain.ViolationCode;

/**
 * A point in time as OTLP sends it: nanoseconds since the Unix epoch. Never negative ({@code INVALID_TIME}).
 *
 * @param value nanoseconds since 1970-01-01T00:00:00Z
 */
public record EpochNanos(long value) {

    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    public EpochNanos {
        require(value >= 0, ViolationCode.INVALID_TIME, "time before the epoch: " + value);
    }

    /** The exact instant. */
    public Instant toInstant() {
        return Instant.ofEpochSecond(value / NANOS_PER_SECOND, value % NANOS_PER_SECOND);
    }

    /**
     * The instant cut down (not rounded) to whole microseconds. PostgreSQL {@code timestamptz} keeps microseconds and
     * would round the nanoseconds, so values are cut before they are stored.
     */
    public Instant toMicrosInstant() {
        return toInstant().truncatedTo(ChronoUnit.MICROS);
    }
}
