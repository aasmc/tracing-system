package ru.aasmc.tracing.collector.opensearch.query;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.SortOrder;
import org.opensearch.client.opensearch._types.aggregations.Aggregation;
import org.opensearch.client.opensearch._types.aggregations.StringTermsBucket;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.opensearch.client.opensearch.core.SearchResponse;
import org.opensearch.client.opensearch.core.search.Hit;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.opensearch.codec.DocumentIds;
import ru.aasmc.tracing.collector.persistence.AnalyticsAggregate;
import ru.aasmc.tracing.collector.persistence.AnalyticsGroup;
import ru.aasmc.tracing.collector.persistence.AnalyticsRepository;
import ru.aasmc.tracing.collector.persistence.AnalyticsWindow;
import ru.aasmc.tracing.collector.persistence.JdbcAnalyticsRepository;
import tools.jackson.databind.JsonNode;

/**
 * Trace-side analytics поверх тех же exact streams Phase 3. Скалярные счётчики и группы вычисляются страницами trace
 * ID, ошибки — только спанами внутри окна, групповые значения дедуплицируются по trace/value. До 21 группы читаются
 * для прежнего overflow-флага. Operation projection остаётся на JDBC, но matched attributes/group values читаются
 * из OpenSearch. Autocomplete использует composite.
 */
public final class OpenSearchAnalyticsRepository implements AnalyticsRepository {

    private static final int IDS_PAGE = 1_000;
    private static final int GROUP_LIMIT = 21;

    private final OpenSearchQueryExecutor executor;
    private final OpenSearchAttributeSearchRepository search;
    private final OpenSearchAttributeKeyRepository keys;
    private final JdbcAnalyticsRepository operations;
    private final NamedParameterJdbcTemplate jdbc;
    private final String prefix;

    /** Создаёт trace analytics, сохраняя существующий JDBC operation adapter. */
    public OpenSearchAnalyticsRepository(
            OpenSearchQueryExecutor executor,
            OpenSearchAttributeSearchRepository search,
            OpenSearchAttributeKeyRepository keys,
            JdbcAnalyticsRepository operations,
            NamedParameterJdbcTemplate jdbc,
            String prefix) {
        this.executor = executor;
        this.search = search;
        this.keys = keys;
        this.operations = operations;
        this.jdbc = jdbc;
        this.prefix = prefix;
    }

    /** Считает distinct traces и долю с ошибками без приблизительной cardinality. */
    @Override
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
    @Override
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

    /** Считает operations по matched IDs из OpenSearch; пустые критерии используют прежний JDBC запрос. */
    @Override
    public AnalyticsAggregate operations(AnalyticsWindow window, List<KeyValue> criteria, String definitionName) {
        try (OpenSearchReadSession session =
                executor.open(OpenSearchQueries.alias(prefix, "attribute"), OpenSearchQueries.alias(prefix, "span"))) {
            return operations(session, window, criteria, definitionName);
        }
    }

    /** Выполняет operation scalar в общей сессии бизнес-ответа. */
    public AnalyticsAggregate operations(
            OpenSearchReadSession session, AnalyticsWindow window, List<KeyValue> criteria, String definitionName) {
        if (criteria.isEmpty()) {
            return operations.operations(window, criteria, definitionName);
        }
        List<OperationRow> matched = matchedOperations(session, window, criteria, definitionName);
        Set<UUID> ids = new HashSet<>();
        matched.forEach(row -> ids.add(row.id()));
        long errors = matched.stream()
                .filter(OperationRow::hasErrors)
                .map(OperationRow::id)
                .distinct()
                .count();
        return new AnalyticsAggregate(ids.size(), errors);
    }

    /** Группирует operations по distinct values matched ordinary traces, сохраняя прежний предел 21. */
    @Override
    public List<AnalyticsGroup> operationGroups(
            AnalyticsWindow window, List<KeyValue> criteria, String definitionName, String groupByKey) {
        try (OpenSearchReadSession session =
                executor.open(OpenSearchQueries.alias(prefix, "attribute"), OpenSearchQueries.alias(prefix, "span"))) {
            return operationGroups(session, window, criteria, definitionName, groupByKey);
        }
    }

    /** Выполняет operation groups в общей сессии бизнес-ответа. */
    public List<AnalyticsGroup> operationGroups(
            OpenSearchReadSession session,
            AnalyticsWindow window,
            List<KeyValue> criteria,
            String definitionName,
            String groupByKey) {
        List<OperationRow> matched = matchedOperations(session, window, criteria, definitionName);
        Map<UUID, OperationCounter> operations = new HashMap<>();
        matched.forEach(row -> {
            OperationCounter operation =
                    operations.computeIfAbsent(row.id(), ignored -> new OperationCounter(row.hasErrors()));
            operation.traces.add(row.traceId());
        });
        Map<TraceId, Set<String>> groupValues = groupValues(
                session, matched.stream().map(OperationRow::traceId).distinct().toList(), window, groupByKey);
        Map<String, GroupCounter> groups = new HashMap<>();
        operations.forEach((id, operation) -> {
            Set<String> values = new HashSet<>();
            operation.traces.forEach(traceId -> values.addAll(groupValues.getOrDefault(traceId, Set.of())));
            values.forEach(value -> {
                GroupCounter group = groups.computeIfAbsent(value, ignored -> new GroupCounter());
                group.traces++;
                if (operation.hasErrors) {
                    group.errors++;
                }
            });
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

    /** Использует точный composite autocomplete без чтения JDBC ordinary attributes. */
    @Override
    public List<String> attributeValues(String key, String valuePrefix, int limit) {
        return keys.attributeValues(key, valuePrefix, limit);
    }

    private List<OperationRow> matchedOperations(
            OpenSearchReadSession session, AnalyticsWindow window, List<KeyValue> criteria, String definitionName) {
        List<OperationRow> result = new ArrayList<>();
        TraceId cursor = null;
        while (true) {
            List<TraceId> page = matching(session, window, criteria, cursor);
            if (page.isEmpty()) {
                break;
            }
            List<UUID> ids = page.stream().map(TraceId::toUuid).toList();
            result.addAll(jdbc.query(
                    """
                    SELECT i.id, i.has_errors, m.trace_id
                    FROM tc.operation_instance i
                    JOIN tc.operation_trace m ON m.operation_id = i.id
                    WHERE m.trace_id IN (:ids)
                      AND (:definition IS NULL OR i.definition_name = :definition)
                    """,
                    new MapSqlParameterSource().addValue("ids", ids).addValue("definition", definitionName),
                    (rows, index) -> new OperationRow(
                            rows.getObject("id", UUID.class),
                            TraceId.fromUuid(rows.getObject("trace_id", UUID.class)),
                            rows.getBoolean("has_errors"))));
            if (page.size() < IDS_PAGE) {
                break;
            }
            cursor = page.getLast();
        }
        return result;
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
                        .sort(sort ->
                                sort.field(field -> field.field("trace_id").order(SortOrder.Asc)))
                        .sort(sort ->
                                sort.field(field -> field.field("start_time").order(SortOrder.Asc)))
                        .sort(sort -> sort.field(field -> field.field("span_id").order(SortOrder.Asc)))
                        .sort(sort ->
                                sort.field(field -> field.field("received_at").order(SortOrder.Asc)));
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

    private record OperationRow(UUID id, TraceId traceId, boolean hasErrors) {}

    private static final class OperationCounter {
        private final boolean hasErrors;
        private final Set<TraceId> traces = new HashSet<>();

        private OperationCounter(boolean hasErrors) {
            this.hasErrors = hasErrors;
        }
    }

    private static final class GroupCounter {
        private long traces;
        private long errors;
    }
}
