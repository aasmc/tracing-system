package ru.aasmc.tracing.collector.persistence;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import ru.aasmc.tracing.collector.domain.operation.BusinessOperation;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/** Транзакционная запись/чтение проекции операций и её детерминированных checkpoint. */
public interface OperationProjectionRepository {

    Optional<ProjectionCheckpoint> checkpoint(String definitionName);

    void createCheckpoint(ProjectionCheckpoint checkpoint);

    void resetProjection(String definitionName, String fingerprint, Instant now);

    void saveCheckpoint(ProjectionCheckpoint checkpoint);

    /** Записывает/сливает операцию и возвращает число удалённых после merge instance. */
    int project(BusinessOperation operation, TraceId trigger, Instant now);

    Optional<StoredOperation> findByCorrelation(String definitionName, KeyValue start);

    List<StoredOperation> findByTrace(TraceId traceId);

    /** Удаляет обычные неактивные и важные без живых important members операции. */
    int cleanup(Instant now, Duration ordinaryRetention);

    Optional<Instant> latestReceivedAt(List<String> definitionKeys);

    /** Липко отмечает members, у которых уже есть живая important registry строка. */
    void refreshImportantFlags(Instant now);

    /** Узкая advisory lock внутри transaction: конкурентная обработка одного definition запрещена. */
    boolean tryLock(String definitionName);
}
