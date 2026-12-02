package ru.aasmc.tracing.collector.domain.trace;

import static ru.aasmc.tracing.collector.domain.DomainViolationException.require;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import ru.aasmc.tracing.collector.domain.ViolationCode;

/**
 * Момент времени, как его отправляет OTLP: наносекунды с начала эпохи Unix. Никогда не отрицательный
 * ({@code INVALID_TIME}).
 *
 * @param value наносекунды с 1970-01-01T00:00:00Z
 */
public record EpochNanos(long value) {

    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    public EpochNanos {
        require(value >= 0, ViolationCode.INVALID_TIME, "time before the epoch: " + value);
    }

    /** Точный момент времени. */
    public Instant toInstant() {
        return Instant.ofEpochSecond(value / NANOS_PER_SECOND, value % NANOS_PER_SECOND);
    }

    /**
     * Момент времени, усечённый (не округлённый) до целых микросекунд. PostgreSQL {@code timestamptz} хранит
     * микросекунды и округлял бы наносекунды, поэтому значения усекаются до сохранения.
     */
    public Instant toMicrosInstant() {
        return toInstant().truncatedTo(ChronoUnit.MICROS);
    }
}
