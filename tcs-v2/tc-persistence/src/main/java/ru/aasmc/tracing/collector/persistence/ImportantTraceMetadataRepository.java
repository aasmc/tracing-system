package ru.aasmc.tracing.collector.persistence;

import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/** Читает реестр живых важных трейсов для маршрутизации и добавления метаданных. */
public interface ImportantTraceMetadataRepository {

    Optional<ImportantTraceMetadata> findUnexpired(TraceId traceId, Instant now);

    /** Возвращает только неистёкшие идентификаторы из входного набора; отсутствие ключа означает ordinary/404. */
    Map<TraceId, ImportantTraceMetadata> unexpired(Collection<TraceId> traceIds, Instant now);
}
