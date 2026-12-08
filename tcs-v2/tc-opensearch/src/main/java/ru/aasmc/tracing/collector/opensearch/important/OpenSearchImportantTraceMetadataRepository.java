package ru.aasmc.tracing.collector.opensearch.important;

import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.opensearch.client.opensearch.OpenSearchClient;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.ImportantTraceMetadata;
import ru.aasmc.tracing.collector.persistence.ImportantTraceMetadataRepository;

/** Читает live registry realtime и возвращает сохранённые rule snapshots без обращения к текущим настройкам. */
public final class OpenSearchImportantTraceMetadataRepository implements ImportantTraceMetadataRepository {

    private final ImportantOpenSearchStore store;

    /** Создаёт metadata repository для permanent registry index. */
    public OpenSearchImportantTraceMetadataRepository(OpenSearchClient client, String prefix) {
        this.store = new ImportantOpenSearchStore(client, prefix);
    }

    /** Возвращает metadata только при LIVE state и expiresAt строго больше now. */
    @Override
    public Optional<ImportantTraceMetadata> findUnexpired(TraceId traceId, Instant now) {
        return store.registry(traceId)
                .filter(snapshot -> snapshot.document().liveAt(now))
                .map(snapshot -> snapshot.document().metadata());
    }

    /** Проверяет каждый запрошенный ID realtime; expired, DELETING и отсутствующие registry не попадают в map. */
    @Override
    public Map<TraceId, ImportantTraceMetadata> unexpired(Collection<TraceId> traceIds, Instant now) {
        Map<TraceId, ImportantTraceMetadata> result = new LinkedHashMap<>();
        traceIds.stream()
                .distinct()
                .sorted()
                .forEach(traceId -> findUnexpired(traceId, now).ifPresent(metadata -> result.put(traceId, metadata)));
        return Map.copyOf(result);
    }
}
