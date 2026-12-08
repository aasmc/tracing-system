package ru.aasmc.tracing.collector.opensearch.operation;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchReadSession;
import ru.aasmc.tracing.collector.persistence.ImportantOperationFilter;
import ru.aasmc.tracing.collector.persistence.ImportantOperationPosition;
import ru.aasmc.tracing.collector.persistence.ImportantOperationRepository;
import ru.aasmc.tracing.collector.persistence.ImportantTraceMetadataRepository;
import ru.aasmc.tracing.collector.persistence.StoredOperation;

/**
 * Important operations поверх live operation winners. Cursor строго `(startedAt,id)`, candidate expiry только отсекает
 * заведомо старые documents, а окончательное решение даёт realtime live registry каждого member. Expired operation не
 * возвращается даже до projection cleanup; tombstones разрешаются общим projection reader.
 */
public final class OpenSearchImportantOperationRepository implements ImportantOperationRepository {

    private final OpenSearchQueryExecutor executor;
    private final OpenSearchOperationProjectionRepository projection;
    private final ImportantTraceMetadataRepository registry;
    private final String operationIndex;

    /** Создаёт reader с общими projection/live-registry портами и versioned operation index. */
    public OpenSearchImportantOperationRepository(
            OpenSearchQueryExecutor executor,
            OpenSearchOperationProjectionRepository projection,
            ImportantTraceMetadataRepository registry,
            String prefix) {
        this.executor = executor;
        this.projection = projection;
        this.registry = registry;
        operationIndex = prefix + "-operation-v1";
    }

    /** Возвращает первую live-страницу keyset. */
    @Override
    public List<StoredOperation> search(ImportantOperationFilter filter, Instant now, int limit) {
        return searchLive(filter, now, null, limit);
    }

    /** Продолжает keyset строго после `(startedAt,id)` без OFFSET. */
    @Override
    public List<StoredOperation> search(
            ImportantOperationFilter filter, Instant now, ImportantOperationPosition after, int limit) {
        return searchLive(filter, now, after, limit);
    }

    private List<StoredOperation> searchLive(
            ImportantOperationFilter filter, Instant now, @Nullable ImportantOperationPosition after, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("Important operation limit must be positive");
        }
        try (OpenSearchReadSession session = executor.open(operationIndex)) {
            List<OperationDocument> candidates =
                    projection
                            .forImportantOperations(session, filter.from(), filter.to(), filter.definitionName())
                            .stream()
                            .filter(document -> !filter.errorsOnly() || document.hasErrors())
                            .filter(document -> after == null || isAfter(document, after))
                            .filter(document -> document.importantExpiresAt() == null
                                    || document.importantExpiresAt().isAfter(now))
                            .toList();
            List<StoredOperation> result = new ArrayList<>(limit);
            for (OperationDocument document : candidates) {
                Set<TraceId> live = registry.unexpired(
                                document.members().stream()
                                        .map(OperationDocument.Member::traceId)
                                        .toList(),
                                now)
                        .keySet();
                if (!live.isEmpty()) {
                    result.add(document.stored());
                    if (result.size() == limit) {
                        break;
                    }
                }
            }
            return List.copyOf(result);
        }
    }

    private static boolean isAfter(OperationDocument document, ImportantOperationPosition cursor) {
        int byTime = document.startedAt().compareTo(cursor.startedAt());
        return byTime > 0 || byTime == 0 && document.id().compareTo(cursor.operationId()) > 0;
    }
}
