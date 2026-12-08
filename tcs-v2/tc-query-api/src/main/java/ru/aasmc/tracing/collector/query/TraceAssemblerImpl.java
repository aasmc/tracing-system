package ru.aasmc.tracing.collector.query;

import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import ru.aasmc.tracing.collector.domain.trace.ResourceHash;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.SpanKind;
import ru.aasmc.tracing.collector.domain.trace.StatusCode;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.domain.trace.TraceSummary;
import ru.aasmc.tracing.collector.opensearch.important.OpenSearchImportantTraceReader;
import ru.aasmc.tracing.collector.opensearch.important.OpenSearchImportantTraceSummaryRepository;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchReadSession;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchTraceReader;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchTraceSummaryRepository;
import ru.aasmc.tracing.collector.persistence.ImportantTraceMetadata;
import ru.aasmc.tracing.collector.persistence.ImportantTraceMetadataRepository;
import ru.aasmc.tracing.collector.persistence.ResourceRow;
import ru.aasmc.tracing.collector.persistence.SpanRow;
import ru.aasmc.tracing.collector.persistence.TraceReader;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Собирает ordinary спаны и сводку в одной span PIT, ресурсы читает realtime GET из их buckets. Important трейс
 * читается из permanent copies только при живом realtime registry; expired/DELETING дети невидимы. Span ID объединяет
 * оба OpenSearch семейства с приоритетом important, не складывая копии.
 */
@Service
class TraceAssemblerImpl implements TraceAssembler {

    private static final TypeReference<List<Map<String, Object>>> OBJECT_LIST = new TypeReference<>() {};
    private static final HexFormat HEX = HexFormat.of();

    private final OpenSearchTraceReader ordinaryReader;
    private final OpenSearchImportantTraceReader importantReader;
    private final OpenSearchTraceSummaryRepository ordinarySummaries;
    private final OpenSearchImportantTraceSummaryRepository importantSummaries;
    private final OpenSearchQueryExecutor queryExecutor;
    private final QueryProperties properties;
    private final ObjectMapper mapper;
    private final QueryTransactions transactions;
    private final ImportantTraceMetadataRepository importantMetadata;
    private final RetentionSettings retention;
    private final Clock clock;

    TraceAssemblerImpl(
            OpenSearchTraceReader ordinaryReader,
            OpenSearchImportantTraceReader importantReader,
            OpenSearchTraceSummaryRepository ordinarySummaries,
            OpenSearchImportantTraceSummaryRepository importantSummaries,
            OpenSearchQueryExecutor queryExecutor,
            QueryProperties properties,
            ObjectMapper mapper,
            QueryTransactions transactions,
            ImportantTraceMetadataRepository importantMetadata,
            RetentionSettings retention,
            Clock clock) {
        this.ordinaryReader = ordinaryReader;
        this.importantReader = importantReader;
        this.ordinarySummaries = ordinarySummaries;
        this.importantSummaries = importantSummaries;
        this.queryExecutor = queryExecutor;
        this.properties = properties;
        this.mapper = mapper;
        this.transactions = transactions;
        this.importantMetadata = importantMetadata;
        this.retention = retention;
        this.clock = clock;
    }

    @Override
    public TraceView assemble(TraceId traceId) {
        Objects.requireNonNull(traceId, "traceId");
        return transactions.read(() -> doAssemble(traceId));
    }

    @Override
    public SpanMatches spanMatches(SpanId spanId) {
        Objects.requireNonNull(spanId, "spanId");
        return transactions.read(() -> {
            Map<TraceId, TraceReader.SpanMatch> matches = new HashMap<>();
            importantReader
                    .tracesContainingSpan(spanId, properties.maxSpanMatches())
                    .forEach(match -> matches.put(match.traceId(), match));
            try (OpenSearchReadSession session = queryExecutor.open("tc-span-read-v1")) {
                ordinaryReader
                        .tracesContainingSpan(session, spanId, properties.maxSpanMatches())
                        .forEach(match -> matches.putIfAbsent(match.traceId(), match));
            }
            List<TraceReader.SpanMatch> stored = matches.values().stream()
                    .sorted(Comparator.comparing(TraceReader.SpanMatch::start)
                            .reversed()
                            .thenComparing(match -> match.traceId().toUuid(), Comparator.reverseOrder()))
                    .limit(properties.maxSpanMatches())
                    .toList();
            Map<TraceId, ImportantTraceMetadata> metadata = importantMetadata.unexpired(
                    stored.stream().map(TraceReader.SpanMatch::traceId).toList(), clock.instant());
            List<SpanMatches.SpanMatch> views = stored.stream()
                    .map(match -> spanMatch(match, metadata.get(match.traceId())))
                    .toList();
            return new SpanMatches(HEX.toHexDigits(spanId.value()), views);
        });
    }

    /** {@code null} metadata означает ordinary трейс без important-полей. */
    private static SpanMatches.SpanMatch spanMatch(
            TraceReader.SpanMatch match, @Nullable ImportantTraceMetadata metadata) {
        return new SpanMatches.SpanMatch(
                match.traceId().toHex(),
                match.spanName(),
                match.serviceName(),
                match.start(),
                metadata != null,
                metadata == null ? null : metadata.expiresAt(),
                metadata == null ? List.of() : TraceSummaryViews.matchedRules(metadata));
    }

    private TraceView doAssemble(TraceId traceId) {
        ImportantTraceMetadata important =
                importantMetadata.findUnexpired(traceId, clock.instant()).orElse(null);
        if (important != null) {
            List<SpanRow> rows = importantReader.spans(traceId, properties.maxSpansPerTrace() + 1);
            return assembleRows(traceId, rows, important);
        }
        try (OpenSearchReadSession session = queryExecutor.open("tc-span-read-v1")) {
            List<SpanRow> rows = ordinaryReader.spans(
                    session, traceId, clock.instant().minus(retention.window()), properties.maxSpansPerTrace() + 1);
            return assembleRows(session, traceId, rows);
        }
    }

    private TraceView assembleRows(TraceId traceId, List<SpanRow> rows, ImportantTraceMetadata important) {
        if (rows.isEmpty()) {
            throw traceNotFound(traceId);
        }
        TraceSummary summary = importantSummaries.summaries(List.of(traceId)).stream()
                .findFirst()
                .orElseThrow(() -> missingSummary(traceId));
        List<SpanRow> shown =
                rows.size() > properties.maxSpansPerTrace() ? rows.subList(0, properties.maxSpansPerTrace()) : rows;
        return assembleView(traceId, rows, summary, importantReader.resources(resourceHashes(shown)), important);
    }

    private TraceView assembleRows(OpenSearchReadSession session, TraceId traceId, List<SpanRow> rows) {
        if (rows.isEmpty()) {
            throw traceNotFound(traceId);
        }
        TraceSummary summary = ordinarySummaries.summaries(session, List.of(traceId)).stream()
                .findFirst()
                .orElseThrow(() -> missingSummary(traceId));
        boolean truncated = rows.size() > properties.maxSpansPerTrace();
        List<SpanRow> shown = truncated ? rows.subList(0, properties.maxSpansPerTrace()) : rows;
        List<ResourceRow> resources = ordinaryReader.resources(
                session,
                resourceHashes(shown),
                shown.stream().map(SpanRow::receivedAt).toList());
        return assembleView(traceId, rows, summary, resources, null);
    }

    private TraceView assembleView(
            TraceId traceId,
            List<SpanRow> rows,
            TraceSummary summary,
            List<ResourceRow> resources,
            @Nullable ImportantTraceMetadata important) {
        boolean truncated = rows.size() > properties.maxSpansPerTrace();
        List<SpanRow> shown = truncated ? rows.subList(0, properties.maxSpansPerTrace()) : rows;
        TraceSummaryView summaryView =
                important == null ? TraceSummaryViews.view(summary) : TraceSummaryViews.important(summary, important);
        Map<String, ResourceView> resourceViews = resources.stream()
                .collect(Collectors.toMap(
                        row -> HEX.toHexDigits(row.hash()),
                        row -> new ResourceView(row.schemaUrl(), AttributeViews.read(row.attributesJson(), mapper))));
        List<SpanView> spans = shown.stream().map(this::spanView).toList();
        return new TraceView(traceId.toHex(), summaryView, spans, resourceViews, truncated);
    }

    private static List<ResourceHash> resourceHashes(List<SpanRow> rows) {
        return rows.stream()
                .map(row -> new ResourceHash(row.resourceHash()))
                .distinct()
                .toList();
    }

    private static QueryViolationException traceNotFound(TraceId traceId) {
        return new QueryViolationException(
                QueryErrorCode.TRACE_NOT_FOUND, "trace " + traceId.toHex() + " not found within the retention window");
    }

    private static IllegalStateException missingSummary(TraceId traceId) {
        return new IllegalStateException("no summary for stored trace " + traceId.toHex());
    }

    private SpanView spanView(SpanRow row) {
        return new SpanView(
                HEX.toHexDigits(row.spanId()),
                row.parentSpanId() == null ? null : HEX.toHexDigits(row.parentSpanId()),
                row.name(),
                SpanKind.fromCode(row.kind()).name(),
                row.serviceName(),
                row.startTime(),
                row.durationNanos(),
                StatusCode.fromCode(row.statusCode()).name(),
                row.statusMessage(),
                AttributeViews.read(row.attributesJson(), mapper),
                events(row.eventsJson()),
                links(row.linksJson()),
                HEX.toHexDigits(row.resourceHash()),
                new ScopeView(row.scopeName(), row.scopeVersion()),
                row.receivedAt());
    }

    private List<EventView> events(@Nullable String eventsJson) {
        if (eventsJson == null) {
            return List.of();
        }
        return mapper.readValue(eventsJson, OBJECT_LIST).stream()
                .map(event -> new EventView(
                        (String) event.get("name"),
                        Instant.parse((String) event.get("time")),
                        AttributeViews.of(attributes(event.get("attributes")))))
                .toList();
    }

    private List<LinkView> links(@Nullable String linksJson) {
        if (linksJson == null) {
            return List.of();
        }
        return mapper.readValue(linksJson, OBJECT_LIST).stream()
                .map(link -> new LinkView(
                        (String) link.get("traceId"),
                        (String) link.get("spanId"),
                        emptyToNull((String) link.get("traceState")),
                        AttributeViews.of(attributes(link.get("attributes")))))
                .toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> attributes(@Nullable Object value) {
        return value == null ? Map.of() : (Map<String, Object>) value;
    }

    private static @Nullable String emptyToNull(@Nullable String value) {
        return value == null || value.isEmpty() ? null : value;
    }
}
