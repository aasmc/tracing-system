package ru.aasmc.tracing.collector.opensearch.query;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedSet;
import java.util.TreeSet;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.SortOrder;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.opensearch.client.opensearch.core.SearchResponse;
import org.opensearch.client.opensearch.core.search.Hit;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.domain.trace.TraceSummary;
import ru.aasmc.tracing.collector.opensearch.codec.DocumentIds;
import ru.aasmc.tracing.collector.persistence.TraceSummaryRepository;
import tools.jackson.databind.JsonNode;

/**
 * Вычисляет точные ordinary или important summaries потоком search_after в одной PIT. Порядок использует только
 * start_time/span_id/received_at, присутствующие в обеих mappings, поэтому смешанный PIT не требует отсутствующего
 * end_time. Память ограничена 1000 документами страницы и 100 accumulator'ами, а не числом спанов всех трейсов.
 */
public final class OpenSearchTraceSummaryRepository implements TraceSummaryRepository {

    private static final int MAX_TRACE_IDS = 100;
    private static final int PAGE_SIZE = 1_000;

    private final OpenSearchQueryExecutor executor;
    private final String prefix;
    private final String family;

    /** Создаёт repository для ordinary span alias. */
    public OpenSearchTraceSummaryRepository(OpenSearchQueryExecutor executor, String prefix) {
        this(executor, prefix, "span");
    }

    /** Создаёт тот же точный streaming reader для ordinary или important span family. */
    public OpenSearchTraceSummaryRepository(OpenSearchQueryExecutor executor, String prefix, String family) {
        this.executor = executor;
        this.prefix = prefix;
        this.family = family;
    }

    /** Выполняет пакетную сводку в самостоятельной короткой PIT. */
    @Override
    public List<TraceSummary> summaries(Collection<TraceId> traceIds) {
        if (traceIds.isEmpty()) {
            return List.of();
        }
        try (OpenSearchReadSession session = executor.open(OpenSearchQueries.alias(prefix, family))) {
            return summaries(session, traceIds);
        }
    }

    /**
     * Считает count/errors/services/start/end и root без приблизительных агрегаций. Корень — первый спан без parent
     * по start/unsigned span ID, а при его отсутствии — самый ранний спан. Точность времени берётся из исходного
     * _source, а не из форматирования агрегационных значений.
     */
    public List<TraceSummary> summaries(OpenSearchReadSession session, Collection<TraceId> traceIds) {
        List<TraceId> distinct = traceIds.stream().distinct().toList();
        if (distinct.isEmpty()) {
            return List.of();
        }
        if (distinct.size() > MAX_TRACE_IDS) {
            throw new IllegalArgumentException("Trace summary page must contain at most 100 trace IDs");
        }
        List<String> ids = distinct.stream().map(TraceId::toHex).sorted().toList();
        Map<String, SummaryAccumulator> summaries = new LinkedHashMap<>();
        List<FieldValue> after = null;
        while (true) {
            SearchRequest.Builder request = new SearchRequest.Builder()
                    .size(PAGE_SIZE)
                    .source(source -> source.filter(filter -> filter.includes(
                            "trace_id",
                            "span_id",
                            "parent_span_id",
                            "start_time",
                            "end_time",
                            "status_code",
                            "service_name",
                            "name",
                            "received_at")))
                    .query(OpenSearchQueries.and(
                            OpenSearchQueries.terms("trace_id", ids), OpenSearchQueries.family(prefix, family)))
                    .sort(sort -> sort.field(field -> field.field("start_time").order(SortOrder.Asc)))
                    .sort(sort -> sort.field(field -> field.field("span_id").order(SortOrder.Asc)))
                    .sort(sort -> sort.field(field -> field.field("received_at").order(SortOrder.Asc)));
            if (after != null) {
                request.searchAfter(after);
            }
            SearchResponse<JsonNode> response = session.search(request, JsonNode.class);
            List<Hit<JsonNode>> hits = response.hits().hits();
            for (Hit<JsonNode> hit : hits) {
                JsonNode span = hit.source();
                summaries
                        .computeIfAbsent(span.get("trace_id").stringValue(), ignored -> new SummaryAccumulator())
                        .add(span);
            }
            if (hits.size() < PAGE_SIZE) {
                break;
            }
            after = hits.getLast().sort();
        }
        List<TraceSummary> result = new ArrayList<>(summaries.size());
        summaries.values().forEach(summary -> result.add(summary.build()));
        return List.copyOf(result);
    }

    private static final class SummaryAccumulator {
        private String traceId;
        private int spanCount;
        private int errorCount;
        private Instant start;
        private Instant end;
        private final SortedSet<String> serviceNames = new TreeSet<>();
        private Instant rootStart;
        private String rootSpanId;
        private String rootService;
        private String rootName;
        private Instant fallbackStart;
        private String fallbackSpanId;
        private String fallbackService;
        private String fallbackName;

        private void add(JsonNode span) {
            traceId = span.get("trace_id").stringValue();
            Instant spanStart = Instant.parse(span.get("start_time").stringValue());
            Instant spanEnd = Instant.parse(span.get("end_time").stringValue());
            if (spanCount == 0 || spanStart.isBefore(start)) {
                start = spanStart;
            }
            if (spanCount == 0 || spanEnd.isAfter(end)) {
                end = spanEnd;
            }
            spanCount++;
            if (span.get("status_code").intValue() == 2) {
                errorCount++;
            }
            serviceNames.add(span.get("service_name").stringValue());
            String spanId = span.get("span_id").stringValue();
            if (span.get("parent_span_id") == null) {
                if (rootStart == null || earlier(spanStart, spanId, rootStart, rootSpanId)) {
                    rootStart = spanStart;
                    rootSpanId = spanId;
                    rootService = span.get("service_name").stringValue();
                    rootName = span.get("name").stringValue();
                }
            }
            if (fallbackStart == null || earlier(spanStart, spanId, fallbackStart, fallbackSpanId)) {
                fallbackStart = spanStart;
                fallbackSpanId = spanId;
                fallbackService = span.get("service_name").stringValue();
                fallbackName = span.get("name").stringValue();
            }
        }

        private TraceSummary build() {
            boolean rootFound = rootStart != null;
            return new TraceSummary(
                    DocumentIds.traceId(traceId),
                    rootFound ? rootService : fallbackService,
                    rootFound ? rootName : fallbackName,
                    rootFound,
                    start,
                    end,
                    spanCount,
                    errorCount,
                    serviceNames);
        }

        private static boolean earlier(Instant candidate, String candidateId, Instant current, String currentId) {
            int byTime = candidate.compareTo(current);
            return byTime < 0 || (byTime == 0 && candidateId.compareTo(currentId) < 0);
        }
    }
}
