package ru.aasmc.tracing.collector.query;

import java.time.Clock;
import java.time.Instant;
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
import ru.aasmc.tracing.collector.persistence.ImportantTraceMetadata;
import ru.aasmc.tracing.collector.persistence.ImportantTraceMetadataRepository;
import ru.aasmc.tracing.collector.persistence.SpanRow;
import ru.aasmc.tracing.collector.persistence.TraceReader;
import ru.aasmc.tracing.collector.persistence.TraceSummaryRepository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * JDBC-реализация {@link TraceAssembler}: спаны и ресурсы читаются через {@link TraceReader}, сводка — тем же
 * группирующим запросом, что и страницы поиска, поэтому сводка описывает весь трейс, даже когда представление
 * обрезано по числу спанов.
 */
@Service
class TraceAssemblerImpl implements TraceAssembler {

    private static final TypeReference<List<Map<String, Object>>> OBJECT_LIST = new TypeReference<>() {};
    private static final HexFormat HEX = HexFormat.of();

    private final TraceReader reader;
    private final TraceSummaryRepository summaries;
    private final QueryProperties properties;
    private final ObjectMapper mapper;
    private final QueryTransactions transactions;
    private final ImportantTraceMetadataRepository importantMetadata;
    private final Clock clock;

    TraceAssemblerImpl(
            TraceReader reader,
            TraceSummaryRepository summaries,
            QueryProperties properties,
            ObjectMapper mapper,
            QueryTransactions transactions,
            ImportantTraceMetadataRepository importantMetadata,
            Clock clock) {
        this.reader = reader;
        this.summaries = summaries;
        this.properties = properties;
        this.mapper = mapper;
        this.transactions = transactions;
        this.importantMetadata = importantMetadata;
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
            List<TraceReader.SpanMatch> stored = reader.tracesContainingSpan(spanId, properties.maxSpanMatches());
            Map<TraceId, ImportantTraceMetadata> metadata = importantMetadata.unexpired(
                    stored.stream().map(TraceReader.SpanMatch::traceId).toList(), clock.instant());
            List<SpanMatches.SpanMatch> matches = stored.stream()
                    .map(match -> spanMatch(match, metadata.get(match.traceId())))
                    .toList();
            return new SpanMatches(HEX.toHexDigits(spanId.value()), matches);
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
        // запрашивается на один спан больше лимита, чтобы отличить полный трейс от обрезанного
        List<SpanRow> rows = reader.spans(traceId, properties.maxSpansPerTrace() + 1);
        if (rows.isEmpty()) {
            throw new QueryViolationException(
                    QueryErrorCode.TRACE_NOT_FOUND,
                    "trace " + traceId.toHex() + " not found within the retention window");
        }
        boolean truncated = rows.size() > properties.maxSpansPerTrace();
        List<SpanRow> shown = truncated ? rows.subList(0, properties.maxSpansPerTrace()) : rows;
        TraceSummary summary = summaries.summaries(List.of(traceId)).stream()
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("no summary for stored trace " + traceId.toHex()));
        ImportantTraceMetadata important =
                importantMetadata.findUnexpired(traceId, clock.instant()).orElse(null);
        TraceSummaryView summaryView =
                important == null ? TraceSummaryViews.view(summary) : TraceSummaryViews.important(summary, important);
        List<ResourceHash> hashes = shown.stream()
                .map(row -> new ResourceHash(row.resourceHash()))
                .distinct()
                .toList();
        Map<String, ResourceView> resources = reader.resources(hashes).stream()
                .collect(Collectors.toMap(
                        row -> HEX.toHexDigits(row.hash()),
                        row -> new ResourceView(row.schemaUrl(), AttributeViews.read(row.attributesJson(), mapper))));
        List<SpanView> spans = shown.stream().map(this::spanView).toList();
        return new TraceView(traceId.toHex(), summaryView, spans, resources, truncated);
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
