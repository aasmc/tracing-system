package ru.aasmc.tracing.collector.opensearch.query;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.SortOrder;
import org.opensearch.client.opensearch._types.aggregations.CompositeAggregate;
import org.opensearch.client.opensearch._types.aggregations.CompositeAggregation;
import org.opensearch.client.opensearch._types.aggregations.CompositeAggregationSource;
import org.opensearch.client.opensearch._types.query_dsl.Query;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.opensearch.client.opensearch.core.SearchResponse;
import org.opensearch.client.opensearch.core.search.Hit;
import ru.aasmc.tracing.collector.domain.operation.Correlation;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.opensearch.codec.DocumentIds;
import ru.aasmc.tracing.collector.persistence.AnalyticsWindow;
import ru.aasmc.tracing.collector.persistence.TraceAttributeLinks;
import tools.jackson.databind.JsonNode;

/**
 * Ordinary или important attribute links для {@code OperationLinker}. Поиск tracesWith выполняет OR-группу точных пар
 * пар и distinct composite по trace ID; valuesOf получает все нужные trace IDs и ключи страницами, а не N+1 запросами
 * на трейс. _source ограничен пятью полями корреляции, поэтому произвольные атрибуты и ресурсы не читаются.
 */
public final class OpenSearchTraceAttributeLinks implements TraceAttributeLinks {

    private static final int PAGE_SIZE = 1_000;

    private final OpenSearchQueryExecutor executor;
    private final String prefix;
    private final String family;

    /** Создаёт адаптер ordinary attribute alias. */
    public OpenSearchTraceAttributeLinks(OpenSearchQueryExecutor executor, String prefix) {
        this(executor, prefix, "attribute");
    }

    /** Создаёт тот же streaming links reader для ordinary или important attribute family. */
    public OpenSearchTraceAttributeLinks(OpenSearchQueryExecutor executor, String prefix, String family) {
        this.executor = executor;
        this.prefix = prefix;
        this.family = family;
    }

    /** Возвращает наименьшие trace ID при переполнении, сохраняя детерминированный предел обхода операции. */
    @Override
    public Set<TraceId> tracesWith(Collection<KeyValue> values, int limit) {
        List<KeyValue> distinct = values.stream().distinct().toList();
        if (distinct.isEmpty()) {
            return Set.of();
        }
        if (limit < 1) {
            throw new IllegalArgumentException("Correlation trace limit must be positive");
        }
        try (OpenSearchReadSession session = executor.open(OpenSearchQueries.alias(prefix, family))) {
            List<Query> pairs = distinct.stream()
                    .map(value -> OpenSearchQueries.and(
                            OpenSearchQueries.term("key", value.key()), OpenSearchQueries.term("value", value.value())))
                    .toList();
            Query anyPair = Query.of(q -> q.bool(b -> b.should(pairs).minimumShouldMatch("1")));
            Set<TraceId> result = new LinkedHashSet<>();
            Map<String, FieldValue> after = null;
            while (result.size() < limit) {
                CompositeAggregation.Builder composite = traceIdComposite(SortOrder.Asc);
                if (after != null) {
                    composite.after(after);
                }
                SearchRequest.Builder request = new SearchRequest.Builder()
                        .size(0)
                        .query(anyPair)
                        .aggregations("traces", a -> a.composite(composite.build()));
                CompositeAggregate aggregate = session.search(request, Void.class)
                        .aggregations()
                        .get("traces")
                        .composite();
                aggregate.buckets().array().forEach(bucket -> {
                    if (result.size() < limit) {
                        result.add(
                                DocumentIds.traceId(bucket.key().get("trace_id").stringValue()));
                    }
                });
                if (aggregate.buckets().array().isEmpty()) {
                    break;
                }
                after = aggregate.afterKey();
            }
            return result;
        }
    }

    /** Читает плоские корреляции одной серией search_after страниц для всего набора трейсов и ключей. */
    @Override
    public List<Correlation> valuesOf(Collection<TraceId> traces, Collection<String> keys) {
        try (OpenSearchReadSession session = executor.open(OpenSearchQueries.alias(prefix, family))) {
            return valuesOf(session, traces, keys);
        }
    }

    /** Выполняет valuesOf в общей сессии бизнес-ответа, не открывая отдельную PIT на трейс или на сводку. */
    public List<Correlation> valuesOf(
            OpenSearchReadSession session, Collection<TraceId> traces, Collection<String> keys) {
        return valuesOf(session, traces, keys, null);
    }

    /** Добавляет к streaming valuesOf те же receivedAt/startTime ограничения, что у analytics. */
    public List<Correlation> valuesOf(
            OpenSearchReadSession session,
            Collection<TraceId> traces,
            Collection<String> keys,
            @Nullable AnalyticsWindow window) {
        if (traces.isEmpty() || keys.isEmpty()) {
            return List.of();
        }
        {
            List<String> traceIds =
                    traces.stream().map(TraceId::toHex).distinct().sorted().toList();
            List<String> distinctKeys = keys.stream().distinct().sorted().toList();
            List<Query> filters = new ArrayList<>();
            filters.add(OpenSearchQueries.terms("trace_id", traceIds));
            filters.add(OpenSearchQueries.terms("key", distinctKeys));
            if (window != null) {
                filters.add(OpenSearchQueries.receivedAtLeast(window.receivedFrom()));
                filters.add(OpenSearchQueries.range("start_time", window.from(), window.to()));
            }
            Query query = Query.of(q -> q.bool(bool -> bool.filter(filters)));
            List<Correlation> result = new ArrayList<>();
            List<FieldValue> after = null;
            while (true) {
                SearchRequest.Builder request = new SearchRequest.Builder()
                        .size(PAGE_SIZE)
                        .source(source -> source.filter(
                                filter -> filter.includes("trace_id", "span_id", "key", "value", "start_time")))
                        .query(query)
                        .sort(s -> s.field(f -> f.field("trace_id").order(SortOrder.Asc)))
                        .sort(s -> s.field(f -> f.field("start_time").order(SortOrder.Asc)))
                        .sort(s -> s.field(f -> f.field("span_id").order(SortOrder.Asc)))
                        .sort(s -> s.field(f -> f.field("received_at").order(SortOrder.Asc)));
                if (after != null) {
                    request.searchAfter(after);
                }
                SearchResponse<JsonNode> response = session.search(request, JsonNode.class);
                List<Hit<JsonNode>> hits = response.hits().hits();
                for (Hit<JsonNode> hit : hits) {
                    JsonNode source = hit.source();
                    result.add(new Correlation(
                            DocumentIds.traceId(source.get("trace_id").stringValue()),
                            new SpanId(HexFormat.fromHexDigitsToLong(
                                    source.get("span_id").stringValue())),
                            source.get("key").stringValue(),
                            source.get("value").stringValue(),
                            Instant.parse(source.get("start_time").stringValue())));
                }
                if (hits.size() < PAGE_SIZE) {
                    return List.copyOf(result);
                }
                after = hits.getLast().sort();
            }
        }
    }

    private static CompositeAggregation.Builder traceIdComposite(SortOrder order) {
        return new CompositeAggregation.Builder()
                .size(PAGE_SIZE)
                .sources(List.of(Map.of(
                        "trace_id",
                        CompositeAggregationSource.of(
                                s -> s.terms(t -> t.field("trace_id").order(order))))));
    }
}
