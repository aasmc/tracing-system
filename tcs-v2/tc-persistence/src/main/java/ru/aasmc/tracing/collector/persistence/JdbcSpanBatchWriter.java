package ru.aasmc.tracing.collector.persistence;

import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * JDBC-адаптер {@link SpanBatchWriter}: один оператор {@code INSERT … SELECT FROM unnest(…)} на таблицу, все в
 * объемлющей транзакции (своя создаётся, если у вызывающего её нет, поэтому сбой оператора откатывает весь пакет).
 * JSON-колонки передаются как {@code text[]} и приводятся к {@code jsonb[]} в самом операторе; повторная запись
 * конфликтует с естественными уникальными ключами и ничего не вставляет.
 */
@Repository
public class JdbcSpanBatchWriter implements SpanBatchWriter {

    private static final String RESOURCE_UPSERT = """
            INSERT INTO tc.resource (resource_hash, first_seen_at, last_seen_at, schema_url, attributes)
            SELECT r.hash, r.seen_at, r.seen_at, r.schema_url, r.attributes
            FROM unnest(:hashes::bigint[], :seenAt::timestamptz[], :schemaUrls::text[], :attributes::jsonb[])
                 AS r(hash, seen_at, schema_url, attributes)
            ON CONFLICT (resource_hash) DO UPDATE
                SET last_seen_at = EXCLUDED.last_seen_at
                WHERE tc.resource.last_seen_at < EXCLUDED.last_seen_at
            """;

    private static final String SPAN_INSERT = """
            INSERT INTO tc.span (received_at, start_time, span_id, duration_ns, parent_span_id, resource_hash,
                                 trace_id, flags, kind, status_code, service_name, name, scope_name, scope_version,
                                 status_message, trace_state, dropped_counts, scope_attributes, attributes, events,
                                 links)
            SELECT *
            FROM unnest(:receivedAt::timestamptz[], :startTime::timestamptz[], :spanId::bigint[],
                        :durationNs::bigint[], :parentSpanId::bigint[], :resourceHash::bigint[], :traceId::uuid[],
                        :flags::int[], :kind::smallint[], :statusCode::smallint[], :serviceName::text[],
                        :name::text[], :scopeName::text[], :scopeVersion::text[], :statusMessage::text[],
                        :traceState::text[], :droppedCounts::jsonb[], :scopeAttributes::jsonb[],
                        :attributes::jsonb[], :events::jsonb[], :links::jsonb[])
            ON CONFLICT DO NOTHING
            """;

    private static final String ATTRIBUTE_INSERT = """
            INSERT INTO tc.trace_attribute (received_at, start_time, span_id, trace_id, key, value)
            SELECT *
            FROM unnest(:receivedAt::timestamptz[], :startTime::timestamptz[], :spanId::bigint[],
                        :traceId::uuid[], :key::text[], :value::text[])
            ON CONFLICT DO NOTHING
            """;

    private final NamedParameterJdbcTemplate jdbc;
    private final OperationWorkRequestRepository workRequests;

    public JdbcSpanBatchWriter(NamedParameterJdbcTemplate jdbc, OperationWorkRequestRepository workRequests) {
        this.jdbc = jdbc;
        this.workRequests = workRequests;
    }

    @Override
    @Transactional
    public void write(IngestBatch batch) {
        upsertResources(batch.resources());
        insertSpans(batch.spans());
        insertAttributes(batch.attributes());
        if (!batch.spans().isEmpty()) {
            workRequests.request(
                    batch.spans().stream().map(SpanRow::traceId).distinct().toList(),
                    batch.spans().getFirst().receivedAt());
        }
    }

    private void upsertResources(List<ResourceRow> rows) {
        if (rows.isEmpty()) {
            return;
        }
        jdbc.update(
                RESOURCE_UPSERT,
                new JdbcColumns<>(rows)
                        .add("hashes", "bigint", ResourceRow::hash)
                        .add("seenAt", "timestamptz", row -> at(row.seenAt()))
                        .add("schemaUrls", "text", ResourceRow::schemaUrl)
                        .add("attributes", "text", ResourceRow::attributesJson)
                        .parameters());
    }

    private void insertSpans(List<SpanRow> rows) {
        if (rows.isEmpty()) {
            return;
        }
        jdbc.update(
                SPAN_INSERT,
                new JdbcColumns<>(rows)
                        .add("receivedAt", "timestamptz", row -> at(row.receivedAt()))
                        .add("startTime", "timestamptz", row -> at(row.startTime()))
                        .add("spanId", "bigint", SpanRow::spanId)
                        .add("durationNs", "bigint", SpanRow::durationNanos)
                        .add("parentSpanId", "bigint", SpanRow::parentSpanId)
                        .add("resourceHash", "bigint", SpanRow::resourceHash)
                        .add("traceId", "uuid", SpanRow::traceId)
                        .add("flags", "int", SpanRow::flags)
                        .add("kind", "smallint", SpanRow::kind)
                        .add("statusCode", "smallint", SpanRow::statusCode)
                        .add("serviceName", "text", SpanRow::serviceName)
                        .add("name", "text", SpanRow::name)
                        .add("scopeName", "text", SpanRow::scopeName)
                        .add("scopeVersion", "text", SpanRow::scopeVersion)
                        .add("statusMessage", "text", SpanRow::statusMessage)
                        .add("traceState", "text", SpanRow::traceState)
                        .add("droppedCounts", "text", SpanRow::droppedCountsJson)
                        .add("scopeAttributes", "text", SpanRow::scopeAttributesJson)
                        .add("attributes", "text", SpanRow::attributesJson)
                        .add("events", "text", SpanRow::eventsJson)
                        .add("links", "text", SpanRow::linksJson)
                        .parameters());
    }

    private void insertAttributes(List<AttributeRow> rows) {
        if (rows.isEmpty()) {
            return;
        }
        jdbc.update(
                ATTRIBUTE_INSERT,
                new JdbcColumns<>(rows)
                        .add("receivedAt", "timestamptz", row -> at(row.receivedAt()))
                        .add("startTime", "timestamptz", row -> at(row.startTime()))
                        .add("spanId", "bigint", AttributeRow::spanId)
                        .add("traceId", "uuid", AttributeRow::traceId)
                        .add("key", "text", AttributeRow::key)
                        .add("value", "text", AttributeRow::value)
                        .parameters());
    }

    /**
     * Моменты времени внутри массивов передаются текстом в UTC (см. {@link UtcTimestampFormat}).
     */
    private static String at(Instant instant) {
        return UtcTimestampFormat.at(instant);
    }
}
