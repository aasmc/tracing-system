package ru.aasmc.tracing.collector.domain.important;

import static ru.aasmc.tracing.collector.domain.DomainViolationException.require;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import ru.aasmc.tracing.collector.domain.ViolationCode;

/**
 * Срок хранения важного трейса от его первого времени приёма.
 *
 * <p>Срок положителен, не превышает {@value #MAX_DAYS} дней и выражается целым числом секунд, чтобы без потерь
 * сохраняться в базе данных.
 *
 * @param duration длительность хранения
 */
public record ImportantTraceRetention(Duration duration) {

    /** Наибольший разрешённый срок хранения в сутках. */
    public static final long MAX_DAYS = 365;

    /** Наибольший разрешённый срок хранения. */
    public static final Duration MAX = Duration.ofDays(MAX_DAYS);

    public ImportantTraceRetention {
        Objects.requireNonNull(duration, "duration");
        require(
                duration.isPositive(),
                ViolationCode.INVALID_IMPORTANT_TRACE_RETENTION,
                "important trace retention must be positive");
        require(
                duration.compareTo(MAX) <= 0,
                ViolationCode.INVALID_IMPORTANT_TRACE_RETENTION,
                "important trace retention must not exceed " + MAX);
        require(
                duration.getNano() == 0,
                ViolationCode.INVALID_IMPORTANT_TRACE_RETENTION,
                "important trace retention must be a whole number of seconds");
    }

    public long toSeconds() {
        return duration.toSeconds();
    }

    /** Момент истечения трейса, впервые принятого в {@code firstReceivedAt}. */
    public Instant expiresAt(Instant firstReceivedAt) {
        Objects.requireNonNull(firstReceivedAt, "firstReceivedAt");
        return firstReceivedAt.plus(duration);
    }
}
