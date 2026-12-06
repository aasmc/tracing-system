package ru.aasmc.tracing.collector.query;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Важная операция в списке; partial показывает, что часть сохранённых members уже недоступна. */
public record ImportantOperationView(
        UUID id,
        String definition,
        List<String> primaryValues,
        Instant start,
        Instant end,
        boolean hasErrors,
        int errorTraceCount,
        int availableTraceCount,
        boolean important,
        boolean partial,
        boolean truncated) {

    public ImportantOperationView {
        primaryValues = List.copyOf(primaryValues);
    }
}
