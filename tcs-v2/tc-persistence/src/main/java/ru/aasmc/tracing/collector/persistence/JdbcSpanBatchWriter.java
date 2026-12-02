package ru.aasmc.tracing.collector.persistence;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.List;
import java.util.function.Function;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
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

    public JdbcSpanBatchWriter(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public void write(IngestBatch batch) {
        upsertResources(batch.resources());
        insertSpans(batch.spans());
        insertAttributes(batch.attributes());
    }

    private void upsertResources(List<ResourceRow> rows) {
        if (rows.isEmpty()) {
            return;
        }
        jdbc.update(
                RESOURCE_UPSERT,
                new MapSqlParameterSource()
                        .addValue("hashes", JdbcArrays.of("bigint", mapped(rows, ResourceRow::hash)))
                        .addValue("seenAt", JdbcArrays.of("timestamptz", mapped(rows, row -> at(row.seenAt()))))
                        .addValue("schemaUrls", JdbcArrays.of("text", mapped(rows, ResourceRow::schemaUrl)))
                        .addValue("attributes", JdbcArrays.of("text", mapped(rows, ResourceRow::attributesJson))));
    }

    private void insertSpans(List<SpanRow> rows) {
        if (rows.isEmpty()) {
            return;
        }
        jdbc.update(
                SPAN_INSERT,
                new MapSqlParameterSource()
                        .addValue("receivedAt", JdbcArrays.of("timestamptz", mapped(rows, row -> at(row.receivedAt()))))
                        .addValue("startTime", JdbcArrays.of("timestamptz", mapped(rows, row -> at(row.startTime()))))
                        .addValue("spanId", JdbcArrays.of("bigint", mapped(rows, SpanRow::spanId)))
                        .addValue("durationNs", JdbcArrays.of("bigint", mapped(rows, SpanRow::durationNanos)))
                        .addValue("parentSpanId", JdbcArrays.of("bigint", mapped(rows, SpanRow::parentSpanId)))
                        .addValue("resourceHash", JdbcArrays.of("bigint", mapped(rows, SpanRow::resourceHash)))
                        .addValue("traceId", JdbcArrays.of("uuid", mapped(rows, SpanRow::traceId)))
                        .addValue("flags", JdbcArrays.of("int", mapped(rows, SpanRow::flags)))
                        .addValue("kind", JdbcArrays.of("smallint", mapped(rows, SpanRow::kind)))
                        .addValue("statusCode", JdbcArrays.of("smallint", mapped(rows, SpanRow::statusCode)))
                        .addValue("serviceName", JdbcArrays.of("text", mapped(rows, SpanRow::serviceName)))
                        .addValue("name", JdbcArrays.of("text", mapped(rows, SpanRow::name)))
                        .addValue("scopeName", JdbcArrays.of("text", mapped(rows, SpanRow::scopeName)))
                        .addValue("scopeVersion", JdbcArrays.of("text", mapped(rows, SpanRow::scopeVersion)))
                        .addValue("statusMessage", JdbcArrays.of("text", mapped(rows, SpanRow::statusMessage)))
                        .addValue("traceState", JdbcArrays.of("text", mapped(rows, SpanRow::traceState)))
                        .addValue("droppedCounts", JdbcArrays.of("text", mapped(rows, SpanRow::droppedCountsJson)))
                        .addValue("scopeAttributes", JdbcArrays.of("text", mapped(rows, SpanRow::scopeAttributesJson)))
                        .addValue("attributes", JdbcArrays.of("text", mapped(rows, SpanRow::attributesJson)))
                        .addValue("events", JdbcArrays.of("text", mapped(rows, SpanRow::eventsJson)))
                        .addValue("links", JdbcArrays.of("text", mapped(rows, SpanRow::linksJson))));
    }

    private void insertAttributes(List<AttributeRow> rows) {
        if (rows.isEmpty()) {
            return;
        }
        jdbc.update(
                ATTRIBUTE_INSERT,
                new MapSqlParameterSource()
                        .addValue("receivedAt", JdbcArrays.of("timestamptz", mapped(rows, row -> at(row.receivedAt()))))
                        .addValue("startTime", JdbcArrays.of("timestamptz", mapped(rows, row -> at(row.startTime()))))
                        .addValue("spanId", JdbcArrays.of("bigint", mapped(rows, AttributeRow::spanId)))
                        .addValue("traceId", JdbcArrays.of("uuid", mapped(rows, AttributeRow::traceId)))
                        .addValue("key", JdbcArrays.of("text", mapped(rows, AttributeRow::key)))
                        .addValue("value", JdbcArrays.of("text", mapped(rows, AttributeRow::value))));
    }

    /**
     * Моменты времени внутри массивов передаются текстом: кодировщик массивов PgJDBC представляет
     * {@code java.sql.Timestamp} в зоне JVM по умолчанию, а сервер читает его в зоне сессии; явный UTC-текст
     * исключает обе зависимости.
     */
    private static final DateTimeFormatter UTC_MICROS = new DateTimeFormatterBuilder()
            .appendPattern("yyyy-MM-dd HH:mm:ss")
            .appendFraction(ChronoField.NANO_OF_SECOND, 0, 6, true)
            .appendLiteral("+00")
            .toFormatter()
            .withZone(ZoneOffset.UTC);

    private static String at(Instant instant) {
        return UTC_MICROS.format(instant);
    }

    private static <T, R> Object[] mapped(List<T> rows, Function<T, R> mapper) {
        return rows.stream().map(mapper).toArray();
    }
}
