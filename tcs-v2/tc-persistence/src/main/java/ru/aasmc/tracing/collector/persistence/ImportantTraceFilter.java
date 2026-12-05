package ru.aasmc.tracing.collector.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;

/** Фильтр important search; {@code ruleId = null} означает любое правило, пустые criteria — все атрибуты. */
public record ImportantTraceFilter(
        List<KeyValue> criteria,
        Instant from,
        Instant to,
        @Nullable UUID ruleId,
        boolean errorsOnly) {

    public ImportantTraceFilter {
        criteria = List.copyOf(criteria);
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (!from.isBefore(to)) {
            throw new IllegalArgumentException("from must precede to");
        }
    }
}
