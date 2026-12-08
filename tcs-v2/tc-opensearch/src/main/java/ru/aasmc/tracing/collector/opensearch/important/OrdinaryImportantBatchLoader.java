package ru.aasmc.tracing.collector.opensearch.important;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.SortOptions;
import org.opensearch.client.opensearch._types.SortOrder;
import org.opensearch.client.opensearch._types.mapping.FieldType;
import org.opensearch.client.opensearch._types.query_dsl.Query;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.opensearch.client.opensearch.core.SearchResponse;
import org.opensearch.client.opensearch.core.search.Hit;
import ru.aasmc.tracing.collector.opensearch.codec.AttributeDocument;
import ru.aasmc.tracing.collector.opensearch.codec.DocumentIds;
import ru.aasmc.tracing.collector.opensearch.codec.ResourceDocument;
import ru.aasmc.tracing.collector.opensearch.codec.SpanDocument;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchReadSession;
import ru.aasmc.tracing.collector.persistence.AttributeRow;
import ru.aasmc.tracing.collector.persistence.IngestBatch;
import ru.aasmc.tracing.collector.persistence.ResourceRow;
import ru.aasmc.tracing.collector.persistence.SpanRow;
import tools.jackson.databind.JsonNode;

/**
 * Читает живой ordinary batch ограниченными search_after страницами и объединяет его с текущим ingest batch.
 * Все families читаются в одной PIT; wildcard-фильтр по _index сохраняет family-specific sort/mapping контракты.
 */
final class OrdinaryImportantBatchLoader {

    private static final int PAGE_SIZE = 1_000;

    private final OpenSearchQueryExecutor executor;
    private final String prefix;

    OrdinaryImportantBatchLoader(OpenSearchQueryExecutor executor, String prefix) {
        this.executor = executor;
        this.prefix = prefix;
    }

    /** Загружает только запрошенные trace IDs; текущий batch имеет приоритет при одинаковом natural ID. */
    IngestBatch load(Collection<UUID> traceIds, IngestBatch current) {
        if (traceIds.isEmpty()) {
            return new IngestBatch(List.of(), List.of(), List.of());
        }
        List<String> ids =
                traceIds.stream().map(DocumentIds::traceId).distinct().sorted().toList();
        try (OpenSearchReadSession session =
                executor.open(prefix + "-span-read-v1", prefix + "-attribute-read-v1", prefix + "-resource-read-v1")) {
            Map<String, SpanRow> spans = new LinkedHashMap<>();
            readSpans(session, ids).forEach(row -> spans.put(DocumentIds.span(row), row));
            current.spans().stream()
                    .filter(row -> traceIds.contains(row.traceId()))
                    .forEach(row -> spans.put(DocumentIds.span(row), row));
            Map<String, AttributeRow> attributes = new LinkedHashMap<>();
            readAttributes(session, ids).forEach(row -> attributes.put(DocumentIds.attribute(row), row));
            current.attributes().stream()
                    .filter(row -> traceIds.contains(row.traceId()))
                    .forEach(row -> attributes.put(DocumentIds.attribute(row), row));
            Map<Long, ResourceRow> resources = new LinkedHashMap<>();
            List<String> resourceHashes = spans.values().stream()
                    .map(SpanRow::resourceHash)
                    .map(DocumentIds::resourceHash)
                    .distinct()
                    .sorted()
                    .toList();
            if (!resourceHashes.isEmpty()) {
                readResources(session, resourceHashes)
                        .forEach(row -> resources.merge(row.hash(), row, OrdinaryImportantBatchLoader::latest));
            }
            current.resources().stream()
                    .filter(resource ->
                            spans.values().stream().anyMatch(span -> span.resourceHash() == resource.hash()))
                    .forEach(resource ->
                            resources.merge(resource.hash(), resource, OrdinaryImportantBatchLoader::latest));
            return new IngestBatch(
                    List.copyOf(resources.values()), List.copyOf(spans.values()), List.copyOf(attributes.values()));
        }
    }

    /** Читает все ordinary spans запрошенных трейсов без refresh и без материализации других трейсов. */
    private List<SpanRow> readSpans(OpenSearchReadSession session, List<String> traceIds) {
        return search(
                session,
                traceIds,
                "span",
                hit -> SpanDocument.fromJson(hit.source()).toRow());
    }

    /** Читает searchable attributes теми же deterministic tie-breakers, что и ordinary reader. */
    private List<AttributeRow> readAttributes(OpenSearchReadSession session, List<String> traceIds) {
        return search(
                session,
                traceIds,
                "attribute",
                hit -> AttributeDocument.fromJson(hit.source()).toRow());
    }

    /** Читает bucket resources и оставляет максимальный seen_at для каждого hash. */
    private List<ResourceRow> readResources(OpenSearchReadSession session, List<String> resourceHashes) {
        List<ResourceRow> result = new ArrayList<>();
        List<FieldValue> after = null;
        while (true) {
            SearchRequest.Builder request = new SearchRequest.Builder()
                    .size(PAGE_SIZE)
                    .query(Query.of(outerQuery -> outerQuery.bool(bool -> bool.filter(List.of(
                            familyFilter("resource"),
                            Query.of(query -> query.terms(terms -> terms.field("resource_hash")
                                    .terms(values -> values.value(resourceHashes.stream()
                                            .map(FieldValue::of)
                                            .toList())))))))))
                    .sort(ascending("resource_hash"))
                    .sort(ascending("seen_at"))
                    .sort(ascending("content_hash"));
            if (after != null) {
                request.searchAfter(after);
            }
            SearchResponse<JsonNode> response = session.search(request, JsonNode.class);
            List<Hit<JsonNode>> hits = response.hits().hits();
            hits.forEach(
                    hit -> result.add(ResourceDocument.fromJson(hit.source()).toRow()));
            if (hits.size() < PAGE_SIZE) {
                return result;
            }
            after = hits.getLast().sort();
        }
    }

    /** Общий streaming цикл span/attribute; обе mappings содержат все выбранные sort-поля. */
    private <T> List<T> search(
            OpenSearchReadSession session, List<String> traceIds, String family, Function<Hit<JsonNode>, T> converter) {
        List<T> result = new ArrayList<>();
        List<FieldValue> after = null;
        while (true) {
            SearchRequest.Builder request = new SearchRequest.Builder()
                    .size(PAGE_SIZE)
                    .query(Query.of(outerQuery -> outerQuery.bool(bool -> bool.filter(List.of(
                            familyFilter(family),
                            Query.of(query -> query.terms(terms -> terms.field("trace_id")
                                    .terms(values -> values.value(traceIds.stream()
                                            .map(FieldValue::of)
                                            .toList())))))))))
                    .sort(ascending("trace_id"))
                    .sort(ascending("start_time"))
                    .sort(ascending("span_id"))
                    .sort(ascending("received_at"));
            if (family.equals("attribute")) {
                request.sort(ascending("key")).sort(ascending("value"));
            }
            if (after != null) {
                request.searchAfter(after);
            }
            SearchResponse<JsonNode> response = session.search(request, JsonNode.class);
            List<Hit<JsonNode>> hits = response.hits().hits();
            hits.forEach(hit -> result.add(converter.apply(hit)));
            if (hits.size() < PAGE_SIZE) {
                return result;
            }
            after = hits.getLast().sort();
        }
    }

    private static SortOptions ascending(String name) {
        return SortOptions.of(sort ->
                sort.field(options -> options.field(name).order(SortOrder.Asc).unmappedType(FieldType.Keyword)));
    }

    private Query familyFilter(String family) {
        return Query.of(
                query -> query.wildcard(wildcard -> wildcard.field("_index").value(prefix + "-" + family + "-v1-*")));
    }

    private static ResourceRow latest(ResourceRow left, ResourceRow right) {
        if (left.seenAt() == null) {
            return right;
        }
        if (right.seenAt() == null) {
            return left;
        }
        return right.seenAt().isAfter(left.seenAt()) ? right : left;
    }
}
