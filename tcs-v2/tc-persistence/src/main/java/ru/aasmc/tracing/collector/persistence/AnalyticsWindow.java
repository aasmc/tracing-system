package ru.aasmc.tracing.collector.persistence;

import java.time.Instant;
import java.util.Objects;

/** Фактические границы аналитики и нижняя граница received_at для отсечения партиций с учётом clock skew. */
public record AnalyticsWindow(Instant receivedFrom, Instant from, Instant to) {

    public AnalyticsWindow {
        Objects.requireNonNull(receivedFrom, "receivedFrom");
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (!from.isBefore(to)) {
            throw new IllegalArgumentException("analytics window must have from before to");
        }
    }
}
