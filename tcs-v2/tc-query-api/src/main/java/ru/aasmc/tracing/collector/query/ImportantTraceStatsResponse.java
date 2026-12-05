package ru.aasmc.tracing.collector.query;

import java.time.Instant;
import java.util.Objects;

/** Агрегаты живых важных трейсов за фактически вычисленное окно. */
public record ImportantTraceStatsResponse(
        long total, long errors, double errorRate, Instant from, Instant to, Instant dataAsOf) {

    public ImportantTraceStatsResponse {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(dataAsOf, "dataAsOf");
        if (total < 0 || errors < 0 || errors > total || !Double.isFinite(errorRate) || errorRate < 0) {
            throw new IllegalArgumentException("invalid important trace statistics");
        }
    }
}
