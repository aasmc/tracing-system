package ru.aasmc.tracing.collector.query;

import java.io.IOException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.FieldValue;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import ru.aasmc.tracing.collector.domain.trace.ResourceHash;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchTraceReader;
import ru.aasmc.tracing.collector.persistence.AttributeRow;
import ru.aasmc.tracing.collector.persistence.ImportantCopyResult;
import ru.aasmc.tracing.collector.persistence.ImportantTraceCopy;
import ru.aasmc.tracing.collector.persistence.JdbcImportantTraceWriter;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequestRepository;
import ru.aasmc.tracing.collector.persistence.ResourceRow;
import ru.aasmc.tracing.collector.persistence.SpanRow;
import tools.jackson.databind.JsonNode;

/** Собирает important children из OpenSearch, сохраняя production JDBC important registry и readers. */
class OpenSearchImportantFixtureWriter extends JdbcImportantTraceWriter {

    private static final String SPAN_INSERT = """
            INSERT INTO tc.important_span (received_at, start_time, span_id, duration_ns, parent_span_id,
                resource_hash, trace_id, flags, kind, status_code, service_name, name, scope_name, scope_version,
                status_message, trace_state, dropped_counts, scope_attributes, attributes, events, links)
            VALUES (:receivedAt, :startTime, :spanId, :durationNs, :parentSpanId, :resourceHash, :traceId,
                :flags, :kind, :statusCode, :serviceName, :name, :scopeName, :scopeVersion, :statusMessage,
                :traceState, :droppedCounts::jsonb, :scopeAttributes::jsonb, :attributes::jsonb,
                :events::jsonb, :links::jsonb)
            ON CONFLICT DO NOTHING
            """;
    private static final String ATTRIBUTE_INSERT = """
            INSERT INTO tc.important_trace_attribute (received_at, start_time, span_id, trace_id, key, value)
            VALUES (:receivedAt, :startTime, :spanId, :traceId, :key, :value)
            ON CONFLICT DO NOTHING
            """;
    private static final String RESOURCE_INSERT = """
            INSERT INTO tc.important_resource (resource_hash, schema_url, attributes, last_seen_at)
            VALUES (:resourceHash, :schemaUrl, :attributes::jsonb, :seenAt)
            ON CONFLICT (resource_hash) DO UPDATE
            SET last_seen_at = GREATEST(tc.important_resource.last_seen_at, EXCLUDED.last_seen_at)
            """;

    private final NamedParameterJdbcTemplate jdbc;
    private final OpenSearchTraceReader reader;
    private final OpenSearchClient client;

    OpenSearchImportantFixtureWriter(
            NamedParameterJdbcTemplate jdbc,
            OperationWorkRequestRepository workRequests,
            OpenSearchTraceReader reader,
            OpenSearchClient client) {
        super(jdbc, workRequests);
        this.jdbc = jdbc;
        this.reader = reader;
        this.client = client;
    }

    @Override
    public ImportantCopyResult copyImportant(List<ImportantTraceCopy> traces, Instant now) {
        List<SpanRow> spans = new ArrayList<>();
        List<AttributeRow> attributes = new ArrayList<>();
        for (ImportantTraceCopy trace : traces) {
            TraceId traceId = TraceId.fromUuid(trace.traceId());
            spans.addAll(reader.spans(traceId, 10_000));
            attributes.addAll(readAttributes(traceId));
        }
        ImportantCopyResult result = super.copyImportant(traces, now);
        spans.forEach(this::insertSpan);
        attributes.forEach(this::insertAttribute);
        insertResources(spans);
        return result;
    }

    private List<AttributeRow> readAttributes(TraceId traceId) {
        try {
            var response = client.search(
                    search -> search.index("tc-attribute-read-v1")
                            .size(10_000)
                            .trackTotalHits(total -> total.enabled(true))
                            .query(query ->
                                    query.term(term -> term.field("trace_id").value(FieldValue.of(traceId.toHex())))),
                    JsonNode.class);
            if (response.hits().total().value() > 10_000) {
                throw new IllegalStateException("Important fixture exceeds the small attribute page");
            }
            List<AttributeRow> result = new ArrayList<>();
            response.hits().hits().forEach(hit -> {
                JsonNode source = hit.source();
                result.add(new AttributeRow(
                        Instant.parse(source.get("received_at").stringValue()),
                        Instant.parse(source.get("start_time").stringValue()),
                        HexFormat.fromHexDigitsToLong(source.get("span_id").stringValue()),
                        traceId.toUuid(),
                        source.get("key").stringValue(),
                        source.get("value").stringValue()));
            });
            return result;
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot read OpenSearch important fixture attributes", exception);
        }
    }

    private void insertSpan(SpanRow row) {
        jdbc.update(
                SPAN_INSERT,
                new MapSqlParameterSource()
                        .addValue("receivedAt", Timestamp.from(row.receivedAt()))
                        .addValue("startTime", Timestamp.from(row.startTime()))
                        .addValue("spanId", row.spanId())
                        .addValue("durationNs", row.durationNanos())
                        .addValue("parentSpanId", row.parentSpanId())
                        .addValue("resourceHash", row.resourceHash())
                        .addValue("traceId", row.traceId())
                        .addValue("flags", row.flags())
                        .addValue("kind", row.kind())
                        .addValue("statusCode", row.statusCode())
                        .addValue("serviceName", row.serviceName())
                        .addValue("name", row.name())
                        .addValue("scopeName", row.scopeName())
                        .addValue("scopeVersion", row.scopeVersion())
                        .addValue("statusMessage", row.statusMessage())
                        .addValue("traceState", row.traceState())
                        .addValue("droppedCounts", row.droppedCountsJson())
                        .addValue("scopeAttributes", row.scopeAttributesJson())
                        .addValue("attributes", row.attributesJson())
                        .addValue("events", row.eventsJson())
                        .addValue("links", row.linksJson()));
    }

    private void insertAttribute(AttributeRow row) {
        jdbc.update(
                ATTRIBUTE_INSERT,
                new MapSqlParameterSource()
                        .addValue("receivedAt", Timestamp.from(row.receivedAt()))
                        .addValue("startTime", Timestamp.from(row.startTime()))
                        .addValue("spanId", row.spanId())
                        .addValue("traceId", row.traceId())
                        .addValue("key", row.key())
                        .addValue("value", row.value()));
    }

    private void insertResources(List<SpanRow> spans) {
        Map<Long, Instant> seenAt = new HashMap<>();
        spans.forEach(span -> seenAt.merge(
                span.resourceHash(), span.receivedAt(), (left, right) -> left.isAfter(right) ? left : right));
        if (seenAt.isEmpty()) {
            return;
        }
        List<ResourceHash> hashes =
                seenAt.keySet().stream().map(ResourceHash::new).toList();
        for (ResourceRow resource :
                reader.resources(hashes, spans.stream().map(SpanRow::receivedAt).toList())) {
            jdbc.update(
                    RESOURCE_INSERT,
                    new MapSqlParameterSource()
                            .addValue("resourceHash", resource.hash())
                            .addValue("schemaUrl", resource.schemaUrl())
                            .addValue("attributes", resource.attributesJson())
                            .addValue("seenAt", Timestamp.from(seenAt.get(resource.hash()))));
        }
    }
}
