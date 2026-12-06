package ru.aasmc.tracing.collector.persistence;

import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/** Диагностика последнего обработанного trace; pending selection эти поля не использует. */
public record ProjectionCheckpoint(
        String definitionName,
        String fingerprint,
        @Nullable Instant lastReceivedAt,
        @Nullable TraceId lastTraceId,
        Instant projectedAt) {

    public ProjectionCheckpoint {
        Objects.requireNonNull(definitionName, "definitionName");
        Objects.requireNonNull(fingerprint, "fingerprint");
        Objects.requireNonNull(projectedAt, "projectedAt");
        if ((lastReceivedAt == null) != (lastTraceId == null)) {
            throw new IllegalArgumentException("checkpoint position must be either complete or empty");
        }
    }
}
