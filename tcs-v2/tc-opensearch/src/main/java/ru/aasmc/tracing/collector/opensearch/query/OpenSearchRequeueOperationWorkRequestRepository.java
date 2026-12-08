package ru.aasmc.tracing.collector.opensearch.query;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.JdbcOperationWorkRequestRepository;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequest;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequestRepository;

/**
 * Сохраняет JDBC work queue, но initial/fingerprint requeue дополняет ordinary trace IDs из OpenSearch. Остальные
 * операции делегируются без изменений: request/CAS pending, completed cleanup и important requeue не переносятся.
 */
public final class OpenSearchRequeueOperationWorkRequestRepository implements OperationWorkRequestRepository {

    private static final int PAGE_SIZE = 1_000;

    private final OpenSearchQueryExecutor executor;
    private final JdbcOperationWorkRequestRepository jdbc;
    private final String prefix;

    /** Создаёт decorator для текущего JDBC work queue и ordinary span alias. */
    public OpenSearchRequeueOperationWorkRequestRepository(
            OpenSearchQueryExecutor executor, JdbcOperationWorkRequestRepository jdbc, String prefix) {
        this.executor = executor;
        this.jdbc = jdbc;
        this.prefix = prefix;
    }

    /** Делегирует публикацию новой работы текущему JDBC repository. */
    @Override
    public void request(Collection<UUID> traceIds, Instant now) {
        jdbc.request(traceIds, now);
    }

    /** Делегирует bounded pending stream текущему JDBC repository. */
    @Override
    public List<OperationWorkRequest> nextPending(int limit) {
        return jdbc.nextPending(limit);
    }

    /** Делегирует CAS markProcessed текущему JDBC repository. */
    @Override
    public void markProcessed(OperationWorkRequest request) {
        jdbc.markProcessed(request);
    }

    /**
     * Перечисляет ordinary trace ID keyset-страницами и публикует их с текущим now, затем вызывает прежний important
     * requeue. Это сохраняет checkpoint timestamp и не даёт completed ordinary request удалиться по исходному receivedAt.
     */
    @Override
    public void requeueLiveTraces(Instant now) {
        try (OpenSearchReadSession session = executor.open(OpenSearchQueries.alias(prefix, "span"))) {
            var filter = OpenSearchQueries.family(prefix, "span");
            TraceId cursor = null;
            while (true) {
                List<TraceId> page = new IntersectingTraceIdStream(
                                List.of(new TraceIdCursorStream(session, filter, cursor, PAGE_SIZE)))
                        .nextPage(PAGE_SIZE);
                if (page.isEmpty()) {
                    break;
                }
                List<UUID> ids = new ArrayList<>(page.size());
                page.forEach(traceId -> ids.add(traceId.toUuid()));
                jdbc.request(ids, now);
                if (page.size() < PAGE_SIZE) {
                    break;
                }
                cursor = page.getLast();
            }
        }
        jdbc.requeueLiveTraces(now);
    }

    /** Делегирует удаление completed work текущему JDBC repository. */
    @Override
    public void deleteCompletedBefore(Instant cutoff) {
        jdbc.deleteCompletedBefore(cutoff);
    }
}
