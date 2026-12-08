package ru.aasmc.tracing.collector.opensearch.operation;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.opensearch.client.json.JsonData;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.SortOrder;
import org.opensearch.client.opensearch._types.query_dsl.Query;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.opensearch.client.opensearch.core.SearchResponse;
import org.opensearch.client.opensearch.core.search.Hit;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.opensearch.operation.OpenSearchLeaseRepository.Lease;
import ru.aasmc.tracing.collector.opensearch.operation.OperationHttpClient.HttpResult;
import ru.aasmc.tracing.collector.opensearch.query.IntersectingTraceIdStream;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueries;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchReadSession;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchTraceIdStreams;
import ru.aasmc.tracing.collector.opensearch.query.TraceIdCursorStream;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequest;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequestRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Versioned work queue на одном документе trace ID. Request всегда увеличивает request_version и ставит pending=true;
 * markProcessed закрывает только захваченную версию и только текущим fencing owner. Поэтому request во время project,
 * replay после processed и stop-the-world старого scheduler не теряют и не дублируют логическую работу.
 */
public final class OpenSearchOperationWorkRequestRepository implements OperationWorkRequestRepository {

    public static final String PROJECTION_LEASE_NAME = "operation-projection";
    private static final int MAX_ATTEMPTS = 5;
    private static final int REQUEUE_PAGE_SIZE = 1_000;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final OperationHttpClient http;
    private final OpenSearchQueryExecutor executor;
    private final OpenSearchLeaseRepository leases;
    private final String index;
    private final String prefix;
    private final String owner;
    private final Clock clock;

    /** Создаёт queue с общим lease механизмом и owner конкретного projector instance. */
    public OpenSearchOperationWorkRequestRepository(
            OpenSearchClient client,
            OpenSearchQueryExecutor executor,
            OpenSearchLeaseRepository leases,
            String prefix,
            String owner,
            Clock clock) {
        http = new OperationHttpClient(client);
        this.executor = executor;
        this.leases = leases;
        index = prefix + "-operation-work-v1";
        this.prefix = prefix;
        this.owner = owner;
        this.clock = clock;
    }

    /** Публикует каждый trace ID CAS-upsert; processed_version сохраняется как диагностика последней закрытой версии. */
    @Override
    public void request(Collection<UUID> traceIds, Instant now) {
        traceIds.stream().distinct().sorted().forEach(traceId -> requestOne(TraceId.fromUuid(traceId), now));
    }

    /** Возвращает одну bounded ASC-страницу pending без материализации всей очереди. */
    @Override
    public List<OperationWorkRequest> nextPending(int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("Pending work limit must be positive");
        }
        try (OpenSearchReadSession session = executor.open(index)) {
            SearchRequest.Builder request = new SearchRequest.Builder()
                    .size(limit)
                    .query(Query.of(
                            query -> query.term(term -> term.field("pending").value(FieldValue.of(true)))))
                    .sort(sort -> sort.field(field -> field.field("trace_id").order(SortOrder.Asc)));
            SearchResponse<JsonNode> response = session.search(request, JsonNode.class);
            return response.hits().hits().stream()
                    .map(Hit::source)
                    .map(source -> new OperationWorkRequest(
                            TraceId.parse(source.get("trace_id").stringValue()),
                            source.get("request_version").longValue(),
                            Instant.parse(source.get("last_requested_at").stringValue())))
                    .toList();
        }
    }

    /** Закрывает только captured requestVersion; повтор processed идемпотентен, stale request остаётся pending. */
    @Override
    public void markProcessed(OperationWorkRequest request) {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            Lease lease = leases.current(PROJECTION_LEASE_NAME, owner, clock.instant())
                    .orElseThrow(() -> new IllegalStateException("OpenSearch lease lost: work owner is not current"));
            Snapshot current = get(request.traceId());
            if (current.isEmpty()) {
                return;
            }
            JsonNode source = current.orElseThrow().source();
            if (source.get("fencing_token").longValue() > lease.fencingToken()) {
                throw new IllegalStateException("OpenSearch lease lost: newer work fencing token");
            }
            if (source.get("request_version").longValue() != request.requestVersion()) {
                return;
            }
            if (!source.get("pending").booleanValue()
                    && source.get("processed_version").longValue() == request.requestVersion()) {
                return;
            }
            ObjectNode updated = (ObjectNode) source.deepCopy();
            updated.put("processed_version", request.requestVersion());
            updated.put("pending", false);
            updated.put("fencing_token", lease.fencingToken());
            HttpResult response = put(request.traceId(), updated, current.orElseThrow());
            if (response.status() == 409 || response.status() == 404) {
                continue;
            }
            OperationHttpClient.require(response, "mark work processed", 200);
            return;
        }
        throw new IllegalStateException("Cannot mark work processed after repeated CAS conflicts");
    }

    /** Перечисляет ordinary и live important IDs bounded streams и публикует их той же versioned upsert операцией. */
    @Override
    public void requeueLiveTraces(Instant now) {
        requeueOrdinary(now);
        requeueImportant(now);
    }

    /** Удаляет только закрытые completed documents; конфликтующая concurrent mutation не скрывается. */
    @Override
    public void deleteCompletedBefore(Instant cutoff) {
        ObjectNode body = JSON.createObjectNode();
        body.put("conflicts", "abort");
        ObjectNode bool = body.putObject("query").putObject("bool");
        var filters = bool.putArray("filter");
        filters.addObject().putObject("term").put("pending", false);
        filters.addObject().putObject("range").putObject("last_requested_at").put("lt", cutoff.toString());
        filters.addObject().putObject("exists").put("field", "processed_version");
        HttpResult response =
                http.request("POST", "/" + index + "/_delete_by_query", Map.of("refresh", "true"), body.toString());
        OperationHttpClient.require(response, "delete completed work", 200);
        if (response.body().path("version_conflicts").longValue() != 0
                || !response.body().path("failures").isEmpty()) {
            throw new IllegalStateException("Completed work cleanup had version conflicts or failures");
        }
    }

    private void requestOne(TraceId traceId, Instant now) {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            Snapshot current = get(traceId);
            ObjectNode source = current.isEmpty()
                    ? newWork(traceId, now)
                    : current.orElseThrow().source().deepCopy();
            if (!current.isEmpty()) {
                source.put("request_version", source.get("request_version").longValue() + 1);
                source.put("last_requested_at", now.toString());
                source.put("pending", true);
            }
            HttpResult response = put(traceId, source, current.isEmpty() ? null : current.orElseThrow());
            if (response.status() == 409) {
                continue;
            }
            OperationHttpClient.require(response, "request work", current.isEmpty() ? 201 : 200);
            return;
        }
        throw new IllegalStateException("Cannot request work after repeated CAS conflicts");
    }

    private Snapshot get(TraceId traceId) {
        HttpResult response =
                http.request("GET", "/" + index + "/_doc/" + traceId.toHex(), Map.of("realtime", "true"), null);
        if (response.status() == 404) {
            return Snapshot.empty();
        }
        OperationHttpClient.require(response, "read work", 200);
        return new Snapshot(
                (ObjectNode) response.body().get("_source"),
                response.body().get("_seq_no").longValue(),
                response.body().get("_primary_term").longValue());
    }

    private HttpResult put(TraceId traceId, ObjectNode source, Snapshot expected) {
        Map<String, String> query = new HashMap<>();
        query.put("refresh", "wait_for");
        query.put("wait_for_active_shards", "1");
        if (expected == null) {
            query.put("op_type", "create");
        } else {
            query.put("if_seq_no", Long.toString(expected.seqNo()));
            query.put("if_primary_term", Long.toString(expected.primaryTerm()));
        }
        return http.request("PUT", "/" + index + "/_doc/" + traceId.toHex(), query, source.toString());
    }

    private static ObjectNode newWork(TraceId traceId, Instant now) {
        ObjectNode source = JSON.createObjectNode();
        source.put("schema_version", 1);
        source.put("trace_id", traceId.toHex());
        source.put("request_version", 1);
        source.putNull("processed_version");
        source.put("pending", true);
        source.put("last_requested_at", now.toString());
        source.put("fencing_token", 0);
        return source;
    }

    private void requeueOrdinary(Instant now) {
        try (OpenSearchReadSession session = executor.open(OpenSearchQueries.alias(prefix, "span"))) {
            TraceId cursor = null;
            while (true) {
                List<TraceId> page = new IntersectingTraceIdStream(List.of(new TraceIdCursorStream(
                                session, OpenSearchQueries.family(prefix, "span"), cursor, REQUEUE_PAGE_SIZE)))
                        .nextPage(REQUEUE_PAGE_SIZE);
                if (page.isEmpty()) {
                    return;
                }
                request(page.stream().map(TraceId::toUuid).toList(), now);
                if (page.size() < REQUEUE_PAGE_SIZE) {
                    return;
                }
                cursor = page.getLast();
            }
        }
    }

    private void requeueImportant(Instant now) {
        Query live = Query.of(query -> query.bool(bool -> bool.filter(Query.of(
                        q -> q.range(range -> range.field("expires_at").gt(JsonData.of(now.toString())))))
                .mustNot(Query.of(q -> q.term(term -> term.field("state").value(FieldValue.of("DELETING")))))));
        try (OpenSearchReadSession session = executor.open(prefix + "-important-registry-v1")) {
            TraceId cursor = null;
            while (true) {
                List<TraceId> page = OpenSearchTraceIdStreams.intersect(
                        session, List.of(live), cursor, REQUEUE_PAGE_SIZE, REQUEUE_PAGE_SIZE, SortOrder.Desc);
                if (page.isEmpty()) {
                    return;
                }
                request(page.stream().map(TraceId::toUuid).toList(), now);
                if (page.size() < REQUEUE_PAGE_SIZE) {
                    return;
                }
                cursor = page.getLast();
            }
        }
    }

    /** Realtime work source и CAS-метаданные; empty означает отсутствие document, а не сбой index. */
    private record Snapshot(ObjectNode source, long seqNo, long primaryTerm) {
        private static Snapshot empty() {
            return new Snapshot(null, 0, 0);
        }

        private boolean isEmpty() {
            return source == null;
        }

        private Snapshot orElseThrow() {
            if (source == null) {
                throw new NoSuchElementException("work snapshot is empty");
            }
            return this;
        }
    }
}
