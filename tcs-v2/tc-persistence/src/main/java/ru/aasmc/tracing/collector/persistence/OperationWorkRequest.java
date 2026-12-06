package ru.aasmc.tracing.collector.persistence;

import java.time.Instant;
import java.util.Objects;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/** Захваченная pending работа; markProcessed принимается только той же request_version. */
public record OperationWorkRequest(TraceId traceId, long requestVersion, Instant lastRequestedAt) {

    public OperationWorkRequest {
        Objects.requireNonNull(traceId, "traceId");
        Objects.requireNonNull(lastRequestedAt, "lastRequestedAt");
        if (requestVersion < 1) {
            throw new IllegalArgumentException("requestVersion must be positive");
        }
    }
}
