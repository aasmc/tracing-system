package ru.aasmc.tracing.collector.opensearch.query;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.SortOrder;
import org.opensearch.client.opensearch._types.aggregations.CompositeAggregate;
import org.opensearch.client.opensearch._types.aggregations.CompositeAggregation;
import org.opensearch.client.opensearch._types.aggregations.CompositeAggregationSource;
import org.opensearch.client.opensearch._types.query_dsl.Query;
import org.opensearch.client.opensearch.core.SearchRequest;
import ru.aasmc.tracing.collector.persistence.AttributeKeyRepository;

/**
 * Точный autocomplete поверх composite-агрегаций. Ключи читаются ASC отдельными страницами до исчерпания; значения
 * используют пару (key,value) ASC, точный key и необязательный prefix только для value. Для значений запрашивается
 * limit+1, поэтому переполнение обнаружено до обрезания ответа и ни один terms(size=N) остаток не остаётся скрытым.
 */
public final class OpenSearchAttributeKeyRepository implements AttributeKeyRepository {

    private final OpenSearchQueryExecutor executor;
    private final String prefix;
    private final int aggregationPageSize;

    /** Создаёт repository с ограниченной composite-страницей. */
    public OpenSearchAttributeKeyRepository(OpenSearchQueryExecutor executor, String prefix, int aggregationPageSize) {
        if (aggregationPageSize < 1) {
            throw new IllegalArgumentException("Composite aggregation page size must be positive");
        }
        this.executor = executor;
        this.prefix = prefix;
        this.aggregationPageSize = aggregationPageSize;
    }

    /** Перечисляет все различные ключи в самостоятельной короткой PIT. */
    @Override
    public List<String> keysSeen() {
        try (OpenSearchReadSession session = executor.open(OpenSearchQueries.alias(prefix, "attribute"))) {
            return keysSeen(session);
        }
    }

    /** Дочитывает composite key stream до пустой страницы, не накапливая документы или приблизительные счётчики. */
    public List<String> keysSeen(OpenSearchReadSession session) {
        List<String> result = new ArrayList<>();
        Map<String, FieldValue> after = null;
        while (true) {
            CompositeAggregation.Builder composite = composite(false);
            if (after != null) {
                composite.after(after);
            }
            SearchRequest.Builder request = new SearchRequest.Builder()
                    .size(0)
                    .aggregations("values", aggregation -> aggregation.composite(composite.build()));
            CompositeAggregate aggregate = session.search(request, Void.class)
                    .aggregations()
                    .get("values")
                    .composite();
            aggregate
                    .buckets()
                    .array()
                    .forEach(bucket -> result.add(bucket.key().get("key").stringValue()));
            if (aggregate.buckets().array().size() < aggregationPageSize || aggregate.afterKey() == null) {
                return List.copyOf(result);
            }
            after = aggregate.afterKey();
        }
    }

    /** Возвращает до limit значений ключа с детерминированным порядком и необязательным prefix. */
    public List<String> attributeValues(String key, String valuePrefix, int limit) {
        try (OpenSearchReadSession session = executor.open(OpenSearchQueries.alias(prefix, "attribute"))) {
            return attributeValues(session, key, valuePrefix, limit);
        }
    }

    /**
     * Читает не более limit+1 уникальных значений в общей сессии. Лишнее значение используется только как доказательство
     * переполнения, а в ответ попадают первые limit; после_key всегда принадлежит текущему PIT и не покидает адаптер.
     */
    public List<String> attributeValues(OpenSearchReadSession session, String key, String valuePrefix, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("Attribute value limit must be positive");
        }
        List<String> result = new ArrayList<>(Math.min(limit + 1, aggregationPageSize));
        Map<String, FieldValue> after = null;
        Query filter = valuePrefix.isEmpty()
                ? OpenSearchQueries.term("key", key)
                : OpenSearchQueries.and(
                        OpenSearchQueries.term("key", key),
                        Query.of(q -> q.prefix(p -> p.field("value").value(valuePrefix))));
        while (result.size() < limit + 1) {
            CompositeAggregation.Builder composite = composite(true);
            if (after != null) {
                composite.after(after);
            }
            SearchRequest.Builder request = new SearchRequest.Builder()
                    .size(0)
                    .query(filter)
                    .aggregations("values", aggregation -> aggregation.composite(composite.build()));
            CompositeAggregate aggregate = session.search(request, Void.class)
                    .aggregations()
                    .get("values")
                    .composite();
            aggregate.buckets().array().forEach(bucket -> {
                if (result.size() < limit + 1) {
                    result.add(bucket.key().get("value").stringValue());
                }
            });
            if (aggregate.buckets().array().isEmpty()
                    || aggregate.buckets().array().size() < aggregationPageSize
                    || aggregate.afterKey() == null) {
                break;
            }
            after = aggregate.afterKey();
        }
        return result.size() > limit ? List.copyOf(result.subList(0, limit)) : List.copyOf(result);
    }

    private CompositeAggregation.Builder composite(boolean includeValue) {
        List<Map<String, CompositeAggregationSource>> sources = new ArrayList<>();
        sources.add(Map.of(
                "key",
                CompositeAggregationSource.of(
                        source -> source.terms(t -> t.field("key").order(SortOrder.Asc)))));
        if (includeValue) {
            sources.add(Map.of(
                    "value",
                    CompositeAggregationSource.of(
                            source -> source.terms(t -> t.field("value").order(SortOrder.Asc)))));
        }
        return new CompositeAggregation.Builder().size(aggregationPageSize).sources(sources);
    }
}
