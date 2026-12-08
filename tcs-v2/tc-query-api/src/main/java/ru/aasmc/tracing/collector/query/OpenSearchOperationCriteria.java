package ru.aasmc.tracing.collector.query;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.opensearch.client.json.JsonData;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.SortOrder;
import org.opensearch.client.opensearch._types.query_dsl.Query;
import ru.aasmc.tracing.collector.domain.operation.Correlation;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchReadSession;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchTraceAttributeLinks;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchTraceIdStreams;
import ru.aasmc.tracing.collector.persistence.AnalyticsWindow;

/** Разрешает критерии operation analytics страницами ordinary OpenSearch attributes в service-owned PIT. */
final class OpenSearchOperationCriteria {

    private static final int PAGE_SIZE = 1_000;

    private final OpenSearchQueryExecutor executor;
    private final OpenSearchTraceAttributeLinks links;
    private final String prefix;

    OpenSearchOperationCriteria(OpenSearchQueryExecutor executor, OpenSearchTraceAttributeLinks links, String prefix) {
        this.executor = executor;
        this.links = links;
        this.prefix = prefix;
    }

    /** Открывает fallback-сессию для вызовов вне AnalyticsService; service-owned PIT передаётся в методы ниже. */
    OpenSearchReadSession open() {
        return executor.open(prefix + "-attribute-read-v1");
    }

    /** Возвращает следующую ASC-страницу trace IDs, у которых все критерии и временные границы совпали. */
    List<TraceId> matchingPage(
            OpenSearchReadSession session, AnalyticsWindow window, List<KeyValue> criteria, @Nullable TraceId after) {
        List<Query> filters = criteria.stream()
                .distinct()
                .map(criterion -> Query.of(query -> query.bool(bool -> bool.filter(List.of(
                        Query.of(q -> q.term(term -> term.field("key").value(FieldValue.of(criterion.key())))),
                        Query.of(q -> q.term(term -> term.field("value").value(FieldValue.of(criterion.value())))),
                        Query.of(q -> q.range(range -> range.field("received_at")
                                .gte(JsonData.of(window.receivedFrom().toString())))),
                        Query.of(q -> q.range(range -> range.field("start_time")
                                .gte(JsonData.of(window.from().toString()))
                                .lt(JsonData.of(window.to().toString())))))))))
                .toList();
        return OpenSearchTraceIdStreams.intersect(session, filters, after, PAGE_SIZE, PAGE_SIZE, SortOrder.Asc);
    }

    /** Читает групповые значения только для текущей страницы member trace IDs и временного окна. */
    List<Correlation> groupValues(
            OpenSearchReadSession session, AnalyticsWindow window, List<TraceId> traceIds, String groupByKey) {
        return links.valuesOf(session, traceIds, List.of(groupByKey), window);
    }
}
