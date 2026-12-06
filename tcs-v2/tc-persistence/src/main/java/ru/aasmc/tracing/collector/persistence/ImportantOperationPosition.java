package ru.aasmc.tracing.collector.persistence;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Позиция keyset-страницы важных операций по возрастанию {@code (started_at, id)}. */
public record ImportantOperationPosition(Instant startedAt, UUID operationId) {

    public ImportantOperationPosition {
        Objects.requireNonNull(startedAt, "startedAt");
        Objects.requireNonNull(operationId, "operationId");
    }
}
