package ru.aasmc.tracing.collector.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/** Сохранённая операция без графа: агрегаты и membership IDs для чтения через current trace summaries. */
public record StoredOperation(
        UUID id,
        String definitionName,
        List<String> primaryValues,
        Instant startedAt,
        Instant endedAt,
        boolean hasErrors,
        boolean truncated,
        Set<TraceId> memberIds) {

    public StoredOperation {
        primaryValues = List.copyOf(primaryValues);
        memberIds = Set.copyOf(memberIds);
    }
}
