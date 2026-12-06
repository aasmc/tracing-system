package ru.aasmc.tracing.collector.persistence;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Транзакционная публикация pending trace IDs после записи спанов и после important classification. */
public interface OperationWorkRequestRepository {

    void request(Collection<UUID> traceIds, Instant now);

    List<OperationWorkRequest> nextPending(int limit);

    /** CAS: если ingest успел увеличить request_version, обновление не выполняется и trace остаётся pending. */
    void markProcessed(OperationWorkRequest request);

    /** Initial/fingerprint rebuild объединяет живые ordinary и unexpired important trace IDs. */
    void requeueLiveTraces(Instant now);

    void deleteCompletedBefore(Instant cutoff);
}
