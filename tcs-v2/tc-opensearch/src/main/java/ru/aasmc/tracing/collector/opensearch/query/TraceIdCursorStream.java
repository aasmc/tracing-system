package ru.aasmc.tracing.collector.opensearch.query;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.SortOrder;
import org.opensearch.client.opensearch._types.aggregations.CompositeAggregate;
import org.opensearch.client.opensearch._types.aggregations.CompositeAggregation;
import org.opensearch.client.opensearch._types.aggregations.CompositeAggregationSource;
import org.opensearch.client.opensearch._types.query_dsl.Query;
import org.opensearch.client.opensearch.core.SearchRequest;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.opensearch.codec.DocumentIds;

/**
 * Один bounded composite-поток уникальных trace ID в порядке DESC. В памяти находится только текущая страница;
 * следующая запрашивается по возвращённому after_key того же PIT. Публичный cursor превращается в начальный after_key,
 * поэтому новая API-страница продолжается строго после указанного ID и не сериализует PIT наружу.
 */
public final class TraceIdCursorStream {

    private final OpenSearchReadSession session;
    private final Query filter;
    private final int pageSize;
    private final SortOrder order;
    private final Deque<TraceId> currentPage = new ArrayDeque<>();
    private Map<String, FieldValue> afterKey;
    private boolean lastPage;
    private boolean exhausted;

    public TraceIdCursorStream(OpenSearchReadSession session, Query filter, TraceId afterTraceId, int pageSize) {
        this(session, filter, afterTraceId, pageSize, SortOrder.Desc);
    }

    /** Создаёт поток выбранного направления; начальный after применяется в том же порядке, что и composite pages. */
    TraceIdCursorStream(
            OpenSearchReadSession session, Query filter, TraceId afterTraceId, int pageSize, SortOrder order) {
        if (pageSize < 1) {
            throw new IllegalArgumentException("Composite aggregation page size must be positive");
        }
        this.session = session;
        this.filter = filter;
        this.pageSize = pageSize;
        this.order = order;
        if (afterTraceId != null) {
            afterKey = Map.of("trace_id", FieldValue.of(afterTraceId.toHex()));
        }
    }

    /** Возвращает текущий ID без продвижения, дочитывая не более одной composite-страницы при необходимости. */
    public TraceId peek() {
        ensurePage();
        return currentPage.peekFirst();
    }

    /** Удаляет текущий ID; следующий вызов peek продолжит ту же страницу или применит её after_key. */
    public TraceId next() {
        ensurePage();
        return currentPage.removeFirst();
    }

    private void ensurePage() {
        if (!currentPage.isEmpty() || exhausted || lastPage) {
            if (currentPage.isEmpty() && lastPage) {
                exhausted = true;
            }
            return;
        }
        CompositeAggregation.Builder composite = new CompositeAggregation.Builder()
                .size(pageSize)
                .sources(List.of(Map.of(
                        "trace_id",
                        CompositeAggregationSource.of(
                                source -> source.terms(t -> t.field("trace_id").order(order))))));
        if (afterKey != null) {
            composite.after(afterKey);
        }
        SearchRequest.Builder request = new SearchRequest.Builder()
                .size(0)
                .query(filter)
                .aggregations("traces", aggregation -> aggregation.composite(composite.build()));
        CompositeAggregate aggregate =
                session.search(request, Void.class).aggregations().get("traces").composite();
        aggregate
                .buckets()
                .array()
                .forEach(bucket -> currentPage.addLast(
                        DocumentIds.traceId(bucket.key().get("trace_id").stringValue())));
        afterKey = aggregate.afterKey();
        if (currentPage.isEmpty()) {
            exhausted = true;
        } else if (aggregate.buckets().array().size() < pageSize || afterKey == null) {
            lastPage = true;
        }
    }
}
