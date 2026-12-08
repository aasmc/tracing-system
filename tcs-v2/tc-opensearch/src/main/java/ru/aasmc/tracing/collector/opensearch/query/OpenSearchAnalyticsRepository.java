package ru.aasmc.tracing.collector.opensearch.query;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.SortOrder;
import org.opensearch.client.opensearch._types.aggregations.Aggregation;
import org.opensearch.client.opensearch._types.aggregations.StringTermsBucket;
import org.opensearch.client.opensearch._types.mapping.FieldType;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.opensearch.client.opensearch.core.SearchResponse;
import org.opensearch.client.opensearch.core.search.Hit;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.opensearch.codec.DocumentIds;
import ru.aasmc.tracing.collector.opensearch.operation.OpenSearchOperationProjectionRepository;
import ru.aasmc.tracing.collector.persistence.AnalyticsAggregate;
import ru.aasmc.tracing.collector.persistence.AnalyticsGroup;
import ru.aasmc.tracing.collector.persistence.AnalyticsRepository;
import ru.aasmc.tracing.collector.persistence.AnalyticsWindow;
import ru.aasmc.tracing.collector.persistence.StoredOperation;
import tools.jackson.databind.JsonNode;

/**
 * Exact trace и operation analytics поверх общих PIT streams. Счётчики не используют cardinality или приближённые
 * агрегации: trace/operation IDs и пары `(operationId,groupValue)` дедуплицируются в Java. Пустые operation criteria
 * применяют started_at window, непустые — точное пересечение trace IDs. До 21 группы сохраняет overflow-контракт.
 */
public final class OpenSearchAnalyticsRepository implements AnalyticsRepository {

    private static final int IDS_PAGE = 1_000;
    private static final int GROUP_LIMIT = 21;

    private final OpenSearchQueryExecutor executor;
    private final OpenSearchAttributeSearchRepository search;
    private final OpenSearchAttributeKeyRepository keys;
    private final String prefix;
    private final @Nullable OpenSearchOperationProjectionRepository operationProjection;

    /** Создаёт trace-only adapter для существующих focused tests без operation projection. */
    public OpenSearchAnalyticsRepository(
            OpenSearchQueryExecutor executor,
            OpenSearchAttributeSearchRepository search,
            OpenSearchAttributeKeyRepository keys,
            String prefix) {
        this(executor, search, keys, prefix, null);
    }

    /** Создаёт полный trace/operation analytics только от OpenSearch documents. */
    public OpenSearchAnalyticsRepository(
            OpenSearchQueryExecutor executor,
            OpenSearchAttributeSearchRepository search,
            OpenSearchAttributeKeyRepository keys,
            String prefix,
            @Nullable OpenSearchOperationProjectionRepository operationProjection) {
        this.executor = executor;
        this.search = search;
        this.keys = keys;
        this.prefix = prefix;
        this.operationProjection = operationProjection;
    }

    /** Считает distinct traces и долю с ошибками без приблизительной cardinality. */
    public AnalyticsAggregate traces(AnalyticsWindow window, List<KeyValue> criteria) {
        try (OpenSearchReadSession session =
                executor.open(OpenSearchQueries.alias(prefix, "attribute"), OpenSearchQueries.alias(prefix, "span"))) {
            return traces(session, window, criteria);
        }
    }

    /** Выполняет scalar analytics в уже открытой сессии всего бизнес-ответа. */
    public AnalyticsAggregate traces(OpenSearchReadSession session, AnalyticsWindow window, List<KeyValue> criteria) {
        int count = 0;
        int errors = 0;
        TraceId cursor = null;
        while (true) {
            List<TraceId> page = matching(session, window, criteria, cursor);
            if (page.isEmpty()) {
                break;
            }
            count += page.size();
            errors += errorIds(session, page, window).size();
            if (page.size() < IDS_PAGE) {
                break;
            }
            cursor = page.getLast();
        }
        return new AnalyticsAggregate(count, errors);
    }

    /** Возвращает до 21 группы по числу distinct traces, сортировка идентична прежнему REST-контракту. */
    public List<AnalyticsGroup> traceGroups(AnalyticsWindow window, List<KeyValue> criteria, String groupByKey) {
        try (OpenSearchReadSession session =
                executor.open(OpenSearchQueries.alias(prefix, "attribute"), OpenSearchQueries.alias(prefix, "span"))) {
            return traceGroups(session, window, criteria, groupByKey);
        }
    }

    /** Выполняет grouped analytics в той же PIT, что scalar/error/group чтения остальных виджетов. */
    public List<AnalyticsGroup> traceGroups(
            OpenSearchReadSession session, AnalyticsWindow window, List<KeyValue> criteria, String groupByKey) {
        Map<String, GroupCounter> groups = new HashMap<>();
        TraceId cursor = null;
        while (true) {
            List<TraceId> page = matching(session, window, criteria, cursor);
            if (page.isEmpty()) {
                break;
            }
            Set<TraceId> errors = errorIds(session, page, window);
            Map<TraceId, Set<String>> values = groupValues(session, page, window, groupByKey);
            values.forEach((traceId, groupValues) -> groupValues.forEach(value -> {
                GroupCounter counter = groups.computeIfAbsent(value, ignored -> new GroupCounter());
                counter.traces++;
                if (errors.contains(traceId)) {
                    counter.errors++;
                }
            }));
            if (page.size() < IDS_PAGE) {
                break;
            }
            cursor = page.getLast();
        }
        return groups.entrySet().stream()
                .sorted(Map.Entry.<String, GroupCounter>comparingByValue(
                                Comparator.comparingLong((GroupCounter counter) -> counter.traces)
                                        .reversed())
                        .thenComparing(Map.Entry::getKey))
                .limit(GROUP_LIMIT)
                .map(entry -> new AnalyticsGroup(entry.getKey(), entry.getValue().traces, entry.getValue().errors))
                .toList();
    }

    /** Использует точный composite autocomplete без чтения JDBC ordinary attributes. */
    public List<String> attributeValues(String key, String valuePrefix, int limit) {
        return keys.attributeValues(key, valuePrefix, limit);
    }

    /** Считает live operation winners в service-owned PIT attribute+span+operation. */
    @Override
    public AnalyticsAggregate operations(
            AnalyticsWindow window, List<KeyValue> criteria, @Nullable String definitionName) {
        try (OpenSearchReadSession session = executor.open(
                OpenSearchQueries.alias(prefix, "attribute"),
                OpenSearchQueries.alias(prefix, "span"),
                prefix + "-operation-v1")) {
            return operations(session, window, criteria, definitionName);
        }
    }

    /** Считает distinct operations/errors; непустые criteria сначала дают точный trace-ID intersection. */
    public AnalyticsAggregate operations(
            OpenSearchReadSession session,
            AnalyticsWindow window,
            List<KeyValue> criteria,
            @Nullable String definitionName) {
        List<StoredOperation> operations = operationCandidates(session, window, criteria, definitionName);
        long count = operations.size();
        long errors = operations.stream().filter(StoredOperation::hasErrors).count();
        return new AnalyticsAggregate(count, errors);
    }

    /** Возвращает до 21 operation groups в service-owned PIT с дедупликацией `(operationId,value)`. */
    @Override
    public List<AnalyticsGroup> operationGroups(
            AnalyticsWindow window, List<KeyValue> criteria, @Nullable String definitionName, String groupByKey) {
        try (OpenSearchReadSession session = executor.open(
                OpenSearchQueries.alias(prefix, "attribute"),
                OpenSearchQueries.alias(prefix, "span"),
                prefix + "-operation-v1")) {
            return operationGroups(session, window, criteria, definitionName, groupByKey);
        }
    }

    /** Читает group values всех members matched operations и сохраняет `(count DESC,value)` ordering. */
    public List<AnalyticsGroup> operationGroups(
            OpenSearchReadSession session,
            AnalyticsWindow window,
            List<KeyValue> criteria,
            @Nullable String definitionName,
            String groupByKey) {
        List<StoredOperation> operations = operationCandidates(session, window, criteria, definitionName);
        List<TraceId> allMembers = operations.stream()
                .flatMap(operation -> operation.memberIds().stream())
                .distinct()
                .sorted()
                .toList();
        Map<TraceId, Set<String>> values = new HashMap<>();
        for (int from = 0; from < allMembers.size(); from += IDS_PAGE) {
            List<TraceId> page = allMembers.subList(from, Math.min(allMembers.size(), from + IDS_PAGE));
            groupValues(session, page, window, groupByKey)
                    .forEach((traceId, groupValues) -> values.computeIfAbsent(traceId, ignored -> new HashSet<>())
                            .addAll(groupValues));
        }
        Map<OperationGroupKey, Boolean> matched = new HashMap<>();
        for (StoredOperation operation : operations) {
            for (TraceId member : operation.memberIds()) {
                for (String value : values.getOrDefault(member, Set.of())) {
                    matched.merge(
                            new OperationGroupKey(operation.id(), value),
                            operation.hasErrors(),
                            (left, right) -> left || right);
                }
            }
        }
        Map<String, GroupCounter> groups = new HashMap<>();
        matched.forEach((key, hasErrors) -> {
            GroupCounter counter = groups.computeIfAbsent(key.value(), ignored -> new GroupCounter());
            counter.traces++;
            if (hasErrors) {
                counter.errors++;
            }
        });
        return groups.entrySet().stream()
                .sorted(Map.Entry.<String, GroupCounter>comparingByValue(
                                Comparator.comparingLong((GroupCounter counter) -> counter.traces)
                                        .reversed())
                        .thenComparing(Map.Entry::getKey))
                .limit(GROUP_LIMIT)
                .map(entry -> new AnalyticsGroup(entry.getKey(), entry.getValue().traces, entry.getValue().errors))
                .toList();
    }

    private List<StoredOperation> operationCandidates(
            OpenSearchReadSession session,
            AnalyticsWindow window,
            List<KeyValue> criteria,
            @Nullable String definitionName) {
        OpenSearchOperationProjectionRepository projection = projection();
        if (criteria.isEmpty()) {
            return projection.forAnalytics(session, window.from(), window.to(), definitionName);
        }
        Set<TraceId> matching = new HashSet<>();
        TraceId cursor = null;
        while (true) {
            List<TraceId> page = matching(session, window, criteria, cursor);
            if (page.isEmpty()) {
                break;
            }
            matching.addAll(page);
            if (page.size() < IDS_PAGE) {
                break;
            }
            cursor = page.getLast();
        }
        return projection.forAnalytics(session, null, null, definitionName).stream()
                .filter(operation -> operation.memberIds().stream().anyMatch(matching::contains))
                .toList();
    }

    private OpenSearchOperationProjectionRepository projection() {
        if (operationProjection == null) {
            throw new IllegalStateException("Operation analytics requires OpenSearch operation projection");
        }
        return operationProjection;
    }

    private List<TraceId> matching(
            OpenSearchReadSession session, AnalyticsWindow window, List<KeyValue> criteria, TraceId after) {
        if (!criteria.isEmpty()) {
            return search.matchingTraces(
                    session, criteria, window.receivedFrom(), window.from(), window.to(), after, IDS_PAGE);
        }
        var filter = OpenSearchQueries.and(
                OpenSearchQueries.family(prefix, "span"),
                OpenSearchQueries.receivedAtLeast(window.receivedFrom()),
                OpenSearchQueries.range("start_time", window.from(), window.to()));
        return new IntersectingTraceIdStream(List.of(new TraceIdCursorStream(session, filter, after, IDS_PAGE)))
                .nextPage(IDS_PAGE);
    }

    private Set<TraceId> errorIds(OpenSearchReadSession session, List<TraceId> traceIds, AnalyticsWindow window) {
        if (traceIds.isEmpty()) {
            return Set.of();
        }
        {
            List<String> ids = traceIds.stream().map(TraceId::toHex).sorted().toList();
            SearchRequest.Builder request = new SearchRequest.Builder()
                    .size(0)
                    .query(OpenSearchQueries.and(
                            OpenSearchQueries.family(prefix, "span"),
                            OpenSearchQueries.terms("trace_id", ids),
                            OpenSearchQueries.receivedAtLeast(window.receivedFrom()),
                            OpenSearchQueries.range("start_time", window.from(), window.to())))
                    .aggregations(
                            "traces",
                            Aggregation.of(a -> a.terms(t -> t.field("trace_id").size(ids.size()))
                                    .aggregations(
                                            "errors",
                                            Aggregation.of(e -> e.filter(f -> f.term(term ->
                                                    term.field("status_code").value(FieldValue.of(2))))))));
            var response = session.search(request, Void.class);
            var aggregate = response.aggregations().get("traces").sterms();
            if (aggregate.sumOtherDocCount() != 0) {
                throw new IllegalStateException("Analytics trace terms were truncated");
            }
            Set<TraceId> result = new HashSet<>();
            for (StringTermsBucket bucket : aggregate.buckets().array()) {
                if (bucket.aggregations().get("errors").filter().docCount() > 0) {
                    result.add(DocumentIds.traceId(bucket.key()));
                }
            }
            return result;
        }
    }

    private Map<TraceId, Set<String>> groupValues(
            OpenSearchReadSession session, List<TraceId> traceIds, AnalyticsWindow window, String groupByKey) {
        if (traceIds.isEmpty()) {
            return Map.of();
        }
        Map<TraceId, Set<String>> result = new HashMap<>();
        {
            List<String> ids = traceIds.stream().map(TraceId::toHex).sorted().toList();
            List<FieldValue> after = null;
            while (true) {
                SearchRequest.Builder request = new SearchRequest.Builder()
                        .size(IDS_PAGE)
                        .source(source -> source.filter(
                                filter -> filter.includes("trace_id", "span_id", "value", "start_time", "received_at")))
                        .query(OpenSearchQueries.and(
                                OpenSearchQueries.terms("trace_id", ids),
                                OpenSearchQueries.term("key", groupByKey),
                                OpenSearchQueries.receivedAtLeast(window.receivedFrom()),
                                OpenSearchQueries.range("start_time", window.from(), window.to())))
                        .sort(sort -> sort.field(field ->
                                field.field("trace_id").order(SortOrder.Asc).unmappedType(FieldType.Keyword)))
                        .sort(sort -> sort.field(field ->
                                field.field("start_time").order(SortOrder.Asc).unmappedType(FieldType.Date)))
                        .sort(sort -> sort.field(field ->
                                field.field("span_id").order(SortOrder.Asc).unmappedType(FieldType.Keyword)))
                        .sort(sort -> sort.field(field ->
                                field.field("received_at").order(SortOrder.Asc).unmappedType(FieldType.Date)));
                if (after != null) {
                    request.searchAfter(after);
                }
                SearchResponse<JsonNode> response = session.search(request, JsonNode.class);
                List<Hit<JsonNode>> hits = response.hits().hits();
                for (Hit<JsonNode> hit : hits) {
                    JsonNode source = hit.source();
                    result.computeIfAbsent(
                                    DocumentIds.traceId(source.get("trace_id").stringValue()),
                                    ignored -> new HashSet<>())
                            .add(source.get("value").stringValue());
                }
                if (hits.size() < IDS_PAGE) {
                    return result;
                }
                after = hits.getLast().sort();
            }
        }
    }

    /** Ключ дедупликации operation/value, а не member/value, чтобы несколько members не увеличивали счёт. */
    private record OperationGroupKey(UUID operationId, String value) {}

    private static final class GroupCounter {
        private long traces;
        private long errors;
    }
}
