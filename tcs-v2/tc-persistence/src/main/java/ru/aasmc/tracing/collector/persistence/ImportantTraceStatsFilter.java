package ru.aasmc.tracing.collector.persistence;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Ограничения important stats; {@code ruleId = null} означает все правила. */
public record ImportantTraceStatsFilter(
        Instant from, Instant to, @Nullable UUID ruleId, boolean errorsOnly) {

    public ImportantTraceStatsFilter {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (!from.isBefore(to)) {
            throw new IllegalArgumentException("from must precede to");
        }
    }
}
