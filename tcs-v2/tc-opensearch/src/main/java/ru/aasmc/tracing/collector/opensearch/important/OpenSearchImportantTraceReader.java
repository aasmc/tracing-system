package ru.aasmc.tracing.collector.opensearch.important;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.SortOrder;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.opensearch.client.opensearch.core.SearchResponse;
import org.opensearch.client.opensearch.core.search.Hit;
import ru.aasmc.tracing.collector.domain.trace.ResourceHash;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.opensearch.codec.DocumentIds;
import ru.aasmc.tracing.collector.opensearch.codec.SpanDocument;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchReadSession;
import ru.aasmc.tracing.collector.persistence.ImportantTraceMetadataRepository;
import ru.aasmc.tracing.collector.persistence.ResourceRow;
import ru.aasmc.tracing.collector.persistence.SpanRow;
import ru.aasmc.tracing.collector.persistence.TraceReader;
import tools.jackson.databind.JsonNode;

/** Читает полные important children только после live-registry проверки и сохраняет порядок/404 ordinary API. */
public final class OpenSearchImportantTraceReader implements TraceReader {

    private static final int PAGE_SIZE = 1_000;

    private final OpenSearchQueryExecutor executor;
    private final ImportantTraceMetadataRepository registry;
    private final Clock clock;
    private final String prefix;

    /** Создаёт reader permanent important indices с realtime visibility filter. */
    public OpenSearchImportantTraceReader(
            OpenSearchQueryExecutor executor, ImportantTraceMetadataRepository registry, Clock clock, String prefix) {
        this.executor = executor;
        this.registry = registry;
        this.clock = clock;
        this.prefix = prefix;
    }

    /** Возвращает пусто для expired/DELETING даже при оставшихся после частичного cleanup spans. */
    @Override
    public List<SpanRow> spans(TraceId traceId, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("Important trace span limit must be positive");
        }
        if (registry.findUnexpired(traceId, clock.instant()).isEmpty()) {
            return List.of();
        }
        List<SpanRow> result = new ArrayList<>(Math.min(limit, PAGE_SIZE));
        try (OpenSearchReadSession session = executor.open(prefix + "-important-span-v1")) {
            List<FieldValue> after = null;
            while (result.size() < limit) {
                SearchRequest.Builder request = new SearchRequest.Builder()
                        .size(Math.min(PAGE_SIZE, limit - result.size()))
                        .query(query ->
                                query.term(term -> term.field("trace_id").value(FieldValue.of(traceId.toHex()))))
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
                hits.forEach(
                        hit -> result.add(SpanDocument.fromJson(hit.source()).toRow()));
                if (hits.isEmpty()) {
                    break;
                }
                after = hits.getLast().sort();
            }
        }
        return List.copyOf(result);
    }

    /** Читает resources страницами и отбрасывает документы без живого registry их trace ID. */
    @Override
    public List<ResourceRow> resources(Collection<ResourceHash> hashes) {
        if (hashes.isEmpty()) {
            return List.of();
        }
        List<String> ids = hashes.stream()
                .map(hash -> DocumentIds.resourceHash(hash.value()))
                .distinct()
                .sorted()
                .toList();
        Map<Long, ResourceRow> result = new LinkedHashMap<>();
        try (OpenSearchReadSession session = executor.open(prefix + "-important-resource-v1")) {
            List<FieldValue> after = null;
            while (true) {
                SearchRequest.Builder request = new SearchRequest.Builder()
                        .size(PAGE_SIZE)
                        .query(query -> query.terms(terms -> terms.field("resource_hash")
                                .terms(values -> values.value(
                                        ids.stream().map(FieldValue::of).toList()))))
                        .sort(sort ->
                                sort.field(field -> field.field("trace_id").order(SortOrder.Asc)))
                        .sort(sort ->
                                sort.field(field -> field.field("resource_hash").order(SortOrder.Asc)))
                        .sort(sort ->
                                sort.field(field -> field.field("content_hash").order(SortOrder.Asc)));
                if (after != null) {
                    request.searchAfter(after);
                }
                SearchResponse<JsonNode> response = session.search(request, JsonNode.class);
                List<Hit<JsonNode>> hits = response.hits().hits();
                addLiveResources(hits, result);
                if (hits.size() < PAGE_SIZE) {
                    break;
                }
                after = hits.getLast().sort();
            }
        }
        return List.copyOf(result.values());
    }

    /** Находит span ID потоком и не позволяет expired children занять место в ограниченном ответе. */
    @Override
    public List<SpanMatch> tracesContainingSpan(SpanId spanId, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("Important span match limit must be positive");
        }
        String id = DocumentIds.spanId(spanId.value());
        List<SpanMatch> result = new ArrayList<>(Math.min(limit, PAGE_SIZE));
        try (OpenSearchReadSession session = executor.open(prefix + "-important-span-v1")) {
            List<FieldValue> after = null;
            while (result.size() < limit) {
                SearchRequest.Builder request = new SearchRequest.Builder()
                        .size(PAGE_SIZE)
                        .query(query -> query.term(term -> term.field("span_id").value(FieldValue.of(id))))
                        .sort(sort ->
                                sort.field(field -> field.field("start_time").order(SortOrder.Desc)))
                        .sort(sort ->
                                sort.field(field -> field.field("trace_id").order(SortOrder.Desc)))
                        .sort(sort ->
                                sort.field(field -> field.field("received_at").order(SortOrder.Desc)));
                if (after != null) {
                    request.searchAfter(after);
                }
                SearchResponse<JsonNode> response = session.search(request, JsonNode.class);
                List<Hit<JsonNode>> hits = response.hits().hits();
                addLiveMatches(hits, result, limit);
                if (hits.size() < PAGE_SIZE) {
                    break;
                }
                after = hits.getLast().sort();
            }
        }
        return List.copyOf(result);
    }

    /** Проверяет registry одной realtime-пакетной фильтрацией для текущей resource page. */
    private void addLiveResources(List<Hit<JsonNode>> hits, Map<Long, ResourceRow> result) {
        List<TraceId> traceIds = hits.stream()
                .map(hit -> hit.source().get("trace_id").stringValue())
                .map(TraceId::parse)
                .distinct()
                .toList();
        Map<TraceId, ?> live = registry.unexpired(traceIds, clock.instant());
        for (Hit<JsonNode> hit : hits) {
            JsonNode source = hit.source();
            TraceId traceId = TraceId.parse(source.get("trace_id").stringValue());
            if (!live.containsKey(traceId)) {
                continue;
            }
            long hash =
                    HexFormat.fromHexDigitsToLong(source.get("resource_hash").stringValue());
            JsonNode schemaUrl = source.get("schema_url");
            result.putIfAbsent(
                    hash,
                    new ResourceRow(
                            hash,
                            source.get("attributes").toString(),
                            schemaUrl == null || schemaUrl.isNull() ? null : schemaUrl.stringValue(),
                            null));
        }
    }

    /** Добавляет только совпадения с живым registry, сохраняя исходные поля SpanMatch. */
    private void addLiveMatches(List<Hit<JsonNode>> hits, List<SpanMatch> result, int limit) {
        List<TraceId> traceIds = hits.stream()
                .map(hit -> hit.source().get("trace_id").stringValue())
                .map(TraceId::parse)
                .distinct()
                .toList();
        Map<TraceId, ?> live = registry.unexpired(traceIds, clock.instant());
        for (Hit<JsonNode> hit : hits) {
            if (result.size() == limit) {
                return;
            }
            JsonNode source = hit.source();
            TraceId traceId = TraceId.parse(source.get("trace_id").stringValue());
            if (live.containsKey(traceId)) {
                result.add(new SpanMatch(
                        traceId,
                        source.get("name").stringValue(),
                        source.get("service_name").stringValue(),
                        Instant.parse(source.get("start_time").stringValue())));
            }
        }
    }
}
