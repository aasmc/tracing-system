package ru.aasmc.tracing.collector.persistence;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import ru.aasmc.tracing.collector.domain.operation.BusinessOperation;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/** Запись/чтение проекции операций и generation checkpoint с CAS/fencing вместо SQL advisory transaction. */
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

    /** Захватывает/продлевает lease definition с монотонным fencing token; активный чужой owner возвращает false. */
    boolean tryLock(String definitionName);
}
