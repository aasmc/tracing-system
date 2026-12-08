package ru.aasmc.tracing.collector.opensearch.query;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.OpenSearchException;
import org.opensearch.client.opensearch._types.SortOrder;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.opensearch.client.opensearch.core.SearchResponse;
import org.opensearch.client.opensearch.core.search.Hit;
import ru.aasmc.tracing.collector.domain.trace.ResourceHash;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.opensearch.codec.DocumentIds;
import ru.aasmc.tracing.collector.opensearch.codec.ResourceDocument;
import ru.aasmc.tracing.collector.opensearch.codec.SpanDocument;
import ru.aasmc.tracing.collector.opensearch.schema.IndexNames;
import ru.aasmc.tracing.collector.persistence.ResourceRow;
import ru.aasmc.tracing.collector.persistence.SpanRow;
import ru.aasmc.tracing.collector.persistence.TraceReader;
import tools.jackson.databind.JsonNode;

/**
 * Ordinary {@link TraceReader} поверх коротких PIT. Спаны трейса читаются search_after в порядке
 * {@code (start_time, span_id, received_at)}; последний компонент лишь различает повторный natural ID в другом bucket.
 * Ресурсы для представления читаются realtime GET только из concrete buckets показанных спанов, без смешивания их
 * mapping со span PIT. Отсутствующий ресурс не считается ошибкой и сохраняет прежнее поведение сборщика.
 */
public final class OpenSearchTraceReader implements TraceReader {

    private static final int PAGE_SIZE = 1_000;

    private final OpenSearchClient client;
    private final OpenSearchQueryExecutor executor;
    private final OpenSearchQueryExceptionTranslator translator = new OpenSearchQueryExceptionTranslator();
    private final String prefix;
    private final Duration bucketDuration;

    /** Создаёт reader для versioned ordinary aliases с общим префиксом. */
    public OpenSearchTraceReader(OpenSearchClient client, OpenSearchQueryExecutor executor, String prefix) {
        this(client, executor, prefix, IndexNames.BUCKET_DURATION);
    }

    /** Создаёт reader с bucket-сеткой, совпадающей с ordinary writer. */
    public OpenSearchTraceReader(
            OpenSearchClient client, OpenSearchQueryExecutor executor, String prefix, Duration bucketDuration) {
        this.client = client;
        this.executor = executor;
        this.prefix = prefix;
        this.bucketDuration = bucketDuration;
    }

    /** Читает трейс в отдельной сессии; сборщик использует перегрузку с общей сессией для спанов и ресурсов. */
    @Override
    public List<SpanRow> spans(TraceId traceId, int limit) {
        try (OpenSearchReadSession session = executor.open(OpenSearchQueries.alias(prefix, "span"))) {
            return spans(session, traceId, limit);
        }
    }

    /**
     * Возвращает до limit спанов без OFFSET. Каждая следующая страница использует sort values последнего реального hit,
     * а не пересчитанные значения времени, поэтому наносекундный порядок и unsigned hex tie-break не теряются.
     */
    public List<SpanRow> spans(OpenSearchReadSession session, TraceId traceId, int limit) {
        return spans(session, traceId, Instant.EPOCH, limit);
    }

    /** Применяет нижнюю границу received_at текущего retention window перед search_after. */
    public List<SpanRow> spans(OpenSearchReadSession session, TraceId traceId, Instant receivedFrom, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("Trace span limit must be positive");
        }
        List<SpanRow> result = new ArrayList<>(Math.min(limit, PAGE_SIZE));
        List<FieldValue> after = null;
        while (result.size() < limit) {
            SearchRequest.Builder request = new SearchRequest.Builder()
                    .size(Math.min(PAGE_SIZE, limit - result.size()))
                    .query(OpenSearchQueries.and(
                            OpenSearchQueries.term("trace_id", traceId.toHex()),
                            OpenSearchQueries.receivedAtLeast(receivedFrom)))
                    .sort(s -> s.field(f -> f.field("start_time").order(SortOrder.Asc)))
                    .sort(s -> s.field(f -> f.field("span_id").order(SortOrder.Asc)))
                    .sort(s -> s.field(f -> f.field("received_at").order(SortOrder.Asc)));
            if (after != null) {
                request.searchAfter(after);
            }
            SearchResponse<JsonNode> response = session.search(request, JsonNode.class);
            List<Hit<JsonNode>> hits = response.hits().hits();
            hits.forEach(hit -> result.add(SpanDocument.fromJson(hit.source()).toRow()));
            if (hits.isEmpty()) {
                break;
            }
            after = hits.getLast().sort();
        }
        return List.copyOf(result);
    }

    /** Читает ресурсы из resource alias в самостоятельной PIT для прямых repository-проверок. */
    @Override
    public List<ResourceRow> resources(Collection<ResourceHash> hashes) {
        if (hashes.isEmpty()) {
            return List.of();
        }
        try (OpenSearchReadSession session = executor.open(OpenSearchQueries.alias(prefix, "resource"))) {
            return resources(session, hashes, List.of());
        }
    }

    /**
     * Читает ресурсы только из buckets, где действительно есть возвращённые спаны. Пустой список receivedAt означает
     * весь resource alias и предназначен только прямому вызову порта. Дубликаты fan-out удаляются по resourceHash.
     */
    public List<ResourceRow> resources(
            OpenSearchReadSession session, Collection<ResourceHash> hashes, Collection<Instant> receivedAt) {
        if (hashes.isEmpty()) {
            return List.of();
        }
        if (!receivedAt.isEmpty()) {
            return realtimeResources(hashes, receivedAt);
        }
        List<String> hashValues = hashes.stream()
                .map(hash -> DocumentIds.resourceHash(hash.value()))
                .distinct()
                .sorted()
                .toList();
        List<String> indices = OpenSearchQueries.concreteBuckets(prefix, "resource", receivedAt, bucketDuration);
        Map<String, ResourceRow> found = new LinkedHashMap<>();
        List<FieldValue> after = null;
        while (found.size() < hashValues.size()) {
            var query = indices.isEmpty()
                    ? OpenSearchQueries.terms("resource_hash", hashValues)
                    : OpenSearchQueries.and(
                            OpenSearchQueries.terms("resource_hash", hashValues),
                            OpenSearchQueries.terms("_index", indices));
            SearchRequest.Builder request = new SearchRequest.Builder()
                    .size(PAGE_SIZE)
                    .query(query)
                    .sort(s -> s.field(f -> f.field("resource_hash").order(SortOrder.Asc)))
                    .sort(s -> s.field(f -> f.field("content_hash").order(SortOrder.Desc)));
            if (after != null) {
                request.searchAfter(after);
            }
            SearchResponse<JsonNode> response = session.search(request, JsonNode.class);
            List<Hit<JsonNode>> hits = response.hits().hits();
            for (Hit<JsonNode> hit : hits) {
                ResourceDocument document = ResourceDocument.fromJson(hit.source());
                ResourceRow row = document.toRow();
                found.putIfAbsent(
                        document.resourceHash(),
                        new ResourceRow(row.hash(), row.attributesJson(), row.schemaUrl(), null));
            }
            if (hits.size() < PAGE_SIZE) {
                break;
            }
            after = hits.getLast().sort();
        }
        return List.copyOf(found.values());
    }

    private List<ResourceRow> realtimeResources(Collection<ResourceHash> hashes, Collection<Instant> receivedAt) {
        Map<String, ResourceRow> found = new LinkedHashMap<>();
        for (ResourceHash hash : hashes) {
            String id = DocumentIds.resourceHash(hash.value());
            for (Instant bucket : receivedAt) {
                String index = IndexNames.bucket(prefix + "-resource-v1-", bucket, bucketDuration)
                        .name();
                try {
                    var response = client.get(
                            get -> get.index(index).id(id).routing(id).realtime(true), JsonNode.class);
                    if (response.found()) {
                        ResourceRow row =
                                ResourceDocument.fromJson(response.source()).toRow();
                        found.putIfAbsent(id, new ResourceRow(row.hash(), row.attributesJson(), row.schemaUrl(), null));
                        break;
                    }
                } catch (OpenSearchException exception) {
                    if (exception.status() != 404) {
                        throw translator.translate("realtime resource GET", exception);
                    }
                } catch (IOException exception) {
                    throw translator.translate("realtime resource GET", exception);
                }
            }
        }
        return List.copyOf(found.values());
    }

    /**
     * Читает bucket-local ресурсы без PIT по deterministic natural ID. Эта перегрузка предназначена test fixtures и
     * вызывающим, которым уже известны buckets спанов; отсутствующий index или документ просто не возвращается.
     */
    public List<ResourceRow> resources(Collection<ResourceHash> hashes, Collection<Instant> receivedAt) {
        if (receivedAt.isEmpty()) {
            return resources(hashes);
        }
        return realtimeResources(hashes, receivedAt);
    }

    /** Выполняет поиск span ID в отдельной PIT; объединение с important остаётся в query-слое. */
    @Override
    public List<SpanMatch> tracesContainingSpan(SpanId spanId, int limit) {
        try (OpenSearchReadSession session = executor.open(OpenSearchQueries.alias(prefix, "span"))) {
            return tracesContainingSpan(session, spanId, limit);
        }
    }

    /**
     * Ищет точный keyword span_id. Основной порядок {@code (start_time DESC, trace_id DESC)} дополнен span_id и
     * received_at только как детерминированным tie-breaker для search_after и повторов в разных buckets.
     */
    public List<SpanMatch> tracesContainingSpan(OpenSearchReadSession session, SpanId spanId, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("Span match limit must be positive");
        }
        List<SpanMatch> result = new ArrayList<>(Math.min(limit, PAGE_SIZE));
        List<FieldValue> after = null;
        String id = DocumentIds.spanId(spanId.value());
        while (result.size() < limit) {
            SearchRequest.Builder request = new SearchRequest.Builder()
                    .size(Math.min(PAGE_SIZE, limit - result.size()))
                    .query(OpenSearchQueries.term("span_id", id))
                    .sort(s -> s.field(f -> f.field("start_time").order(SortOrder.Desc)))
                    .sort(s -> s.field(f -> f.field("trace_id").order(SortOrder.Desc)))
                    .sort(s -> s.field(f -> f.field("span_id").order(SortOrder.Desc)))
                    .sort(s -> s.field(f -> f.field("received_at").order(SortOrder.Desc)));
            if (after != null) {
                request.searchAfter(after);
            }
            SearchResponse<JsonNode> response = session.search(request, JsonNode.class);
            List<Hit<JsonNode>> hits = response.hits().hits();
            for (Hit<JsonNode> hit : hits) {
                JsonNode document = hit.source();
                result.add(new SpanMatch(
                        DocumentIds.traceId(document.get("trace_id").stringValue()),
                        document.get("name").stringValue(),
                        document.get("service_name").stringValue(),
                        Instant.parse(document.get("start_time").stringValue())));
            }
            if (hits.isEmpty()) {
                break;
            }
            after = hits.getLast().sort();
        }
        return List.copyOf(result);
    }
}
