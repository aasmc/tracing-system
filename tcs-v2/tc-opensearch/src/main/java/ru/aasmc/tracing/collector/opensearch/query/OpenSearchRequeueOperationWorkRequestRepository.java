package ru.aasmc.tracing.collector.opensearch.query;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.opensearch.client.json.JsonData;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.SortOrder;
import org.opensearch.client.opensearch._types.query_dsl.Query;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.JdbcOperationWorkRequestRepository;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequest;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequestRepository;

/**
 * Сохраняет JDBC work queue, но initial/fingerprint requeue перечисляет ordinary spans и live important registry
 * из OpenSearch. Остальные операции делегируются без изменений: request/CAS pending и completed cleanup.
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
        requeueImportant(now);
    }

    /** Перечисляет LIVE и неистёкшие registry теми же bounded trace ID pages, не читая PostgreSQL registry. */
    private void requeueImportant(Instant now) {
        Query live = Query.of(query -> query.bool(bool -> bool.filter(Query.of(
                        q -> q.range(range -> range.field("expires_at").gt(JsonData.of(now.toString())))))
                .mustNot(Query.of(q -> q.term(term -> term.field("state").value(FieldValue.of("DELETING")))))));
        try (OpenSearchReadSession session = executor.open(prefix + "-important-registry-v1")) {
            TraceId cursor = null;
            while (true) {
                List<TraceId> page = OpenSearchTraceIdStreams.intersect(
                        session, List.of(live), cursor, PAGE_SIZE, PAGE_SIZE, SortOrder.Desc);
                if (page.isEmpty()) {
                    return;
                }
                jdbc.request(page.stream().map(TraceId::toUuid).toList(), now);
                if (page.size() < PAGE_SIZE) {
                    return;
                }
                cursor = page.getLast();
            }
        }
    }

    /** Делегирует удаление completed work текущему JDBC repository. */
    @Override
    public void deleteCompletedBefore(Instant cutoff) {
        jdbc.deleteCompletedBefore(cutoff);
    }
}
