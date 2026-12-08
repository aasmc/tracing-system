package ru.aasmc.tracing.collector.opensearch.query;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import org.opensearch.client.opensearch._types.query_dsl.Query;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.AttributeSearchRepository;

/**
 * Ordinary attribute search через точные composite-потоки и их bounded k-way пересечение. Повторные key/value пары
 * удаляются до создания запросов. Все критерии разделяют один PIT и последовательно занимают один query permit;
 * границы receivedFrom и [from,to) применяются к каждому потоку независимо от того, на каком спане найдено значение.
 */
public final class OpenSearchAttributeSearchRepository implements AttributeSearchRepository {

    private final OpenSearchQueryExecutor executor;
    private final String prefix;
    private final int aggregationPageSize;

    /** Создаёт repository с фиксированным размером страницы каждого criterion stream. */
    public OpenSearchAttributeSearchRepository(
            OpenSearchQueryExecutor executor, String prefix, int aggregationPageSize) {
        if (aggregationPageSize < 1) {
            throw new IllegalArgumentException("Composite aggregation page size must be positive");
        }
        this.executor = executor;
        this.prefix = prefix;
        this.aggregationPageSize = aggregationPageSize;
    }

    /** Ищет первую страницу в самостоятельной PIT. */
    @Override
    public List<TraceId> matchingTraces(
            Collection<KeyValue> criteria, Instant receivedFrom, Instant from, Instant to, int limit) {
        try (OpenSearchReadSession session = executor.open(OpenSearchQueries.alias(prefix, "attribute"))) {
            return matchingTraces(session, criteria, receivedFrom, from, to, null, limit);
        }
    }

    /** Ищет следующую страницу, инициализируя каждый criterion stream после публичного trace ID cursor. */
    @Override
    public List<TraceId> matchingTraces(
            Collection<KeyValue> criteria,
            Instant receivedFrom,
            Instant from,
            Instant to,
            TraceId afterTraceId,
            int limit) {
        try (OpenSearchReadSession session = executor.open(OpenSearchQueries.alias(prefix, "attribute"))) {
            return matchingTraces(session, criteria, receivedFrom, from, to, afterTraceId, limit);
        }
    }

    /**
     * Выполняет поиск в уже открытой сессии, чтобы attribute search и summaries страницы видели один PIT. Каждый поток
     * начинается после afterTraceId, а пересечение останавливается на limit, который вызывающий задаёт как pageSize+1.
     */
    public List<TraceId> matchingTraces(
            OpenSearchReadSession session,
            Collection<KeyValue> criteria,
            Instant receivedFrom,
            Instant from,
            Instant to,
            TraceId afterTraceId,
            int limit) {
        List<KeyValue> distinct = criteria.stream().distinct().toList();
        if (distinct.isEmpty()) {
            throw new IllegalArgumentException("Attribute search requires at least one criterion");
        }
        List<TraceIdCursorStream> streams = distinct.stream()
                .map(criterion -> new TraceIdCursorStream(
                        session, filter(criterion, receivedFrom, from, to), afterTraceId, aggregationPageSize))
                .toList();
        return new IntersectingTraceIdStream(streams).nextPage(limit);
    }

    private Query filter(KeyValue criterion, Instant receivedFrom, Instant from, Instant to) {
        return OpenSearchQueries.and(
                OpenSearchQueries.family(prefix, "attribute"),
                OpenSearchQueries.term("key", criterion.key()),
                OpenSearchQueries.term("value", criterion.value()),
                OpenSearchQueries.receivedAtLeast(receivedFrom),
                OpenSearchQueries.range("start_time", from, to));
    }
}
