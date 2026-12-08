package ru.aasmc.tracing.collector.persistence;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.aasmc.tracing.collector.domain.trace.ResourceHash;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/** Прямой адаптер важного хранилища без маршрутизации; вызывается после проверки живого registry. */
@Repository("importantTraceReader")
public class JdbcImportantTraceReader implements TraceReader {

    private static final String SPANS = """
            SELECT received_at, start_time, span_id, duration_ns, parent_span_id, resource_hash, trace_id, flags,
                   kind, status_code, service_name, name, scope_name, scope_version, status_message, trace_state,
                   dropped_counts, scope_attributes, attributes, events, links
            FROM tc.important_span
            WHERE trace_id = :traceId
            ORDER BY start_time, (span_id < 0), span_id
            LIMIT :limit
            """;
    private static final String RESOURCES = """
            SELECT resource_hash, schema_url, attributes FROM tc.important_resource
            WHERE resource_hash = ANY (:hashes)
            """;
    private static final String SPAN_MATCHES = """
            SELECT s.trace_id, s.name, s.service_name, s.start_time FROM tc.important_span s
            WHERE s.span_id = :spanId
              AND EXISTS (
                  SELECT 1 FROM tc.important_trace t
                  WHERE t.trace_id = s.trace_id AND t.expires_at > :now)
            ORDER BY s.start_time DESC
            LIMIT :limit
            """;

    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;

    public JdbcImportantTraceReader(NamedParameterJdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public List<SpanRow> spans(TraceId traceId, int limit) {
        return jdbc.query(
                SPANS,
                new MapSqlParameterSource()
                        .addValue("traceId", traceId.toUuid())
                        .addValue("limit", limit),
                JdbcTraceReader.SPAN_ROW);
    }

    @Override
    public List<ResourceRow> resources(Collection<ResourceHash> hashes) {
        if (hashes.isEmpty()) {
            return List.of();
        }
        Long[] values = hashes.stream().map(ResourceHash::value).toArray(Long[]::new);
        return jdbc.query(
                RESOURCES,
                new MapSqlParameterSource().addValue("hashes", JdbcArrays.of("bigint", values)),
                (rows, index) -> new ResourceRow(
                        rows.getLong("resource_hash"),
                        rows.getString("attributes"),
                        rows.getString("schema_url"),
                        null));
    }

    @Override
    public List<SpanMatch> tracesContainingSpan(SpanId spanId, int limit) {
        return jdbc.query(
                SPAN_MATCHES,
                new MapSqlParameterSource()
                        .addValue("spanId", spanId.value())
                        .addValue("now", Timestamp.from(clock.instant()))
                        .addValue("limit", limit),
                (rows, index) -> new SpanMatch(
                        TraceId.fromUuid(rows.getObject("trace_id", UUID.class)),
                        rows.getString("name"),
                        rows.getString("service_name"),
                        rows.getTimestamp("start_time").toInstant()));
    }
}
