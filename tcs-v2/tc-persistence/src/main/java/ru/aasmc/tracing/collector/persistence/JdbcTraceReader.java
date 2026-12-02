package ru.aasmc.tracing.collector.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.aasmc.tracing.collector.domain.trace.ResourceHash;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/** JDBC-адаптер {@link TraceReader}: поиск по индексам — по идентификатору трейса, спана и хешу ресурса. */
@Repository
public class JdbcTraceReader implements TraceReader {

    private static final String SPANS = """
            SELECT received_at, start_time, span_id, duration_ns, parent_span_id, resource_hash, trace_id, flags,
                   kind, status_code, service_name, name, scope_name, scope_version, status_message, trace_state,
                   dropped_counts, scope_attributes, attributes, events, links
            FROM tc.span
            WHERE trace_id = :traceId
            ORDER BY start_time, (span_id < 0), span_id
            LIMIT :limit
            """;

    private static final String RESOURCES =
            "SELECT resource_hash, schema_url, attributes FROM tc.resource WHERE resource_hash = ANY (:hashes)";

    private static final String SPAN_MATCHES = """
            SELECT trace_id, name, service_name, start_time
            FROM tc.span
            WHERE span_id = :spanId
            ORDER BY start_time DESC
            LIMIT :limit
            """;

    private static final RowMapper<SpanRow> SPAN_ROW = JdbcTraceReader::spanRow;

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcTraceReader(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<SpanRow> spans(TraceId traceId, int limit) {
        return jdbc.query(
                SPANS,
                new MapSqlParameterSource()
                        .addValue("traceId", traceId.toUuid())
                        .addValue("limit", limit),
                SPAN_ROW);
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
                new MapSqlParameterSource().addValue("spanId", spanId.value()).addValue("limit", limit),
                (rows, index) -> new SpanMatch(
                        TraceId.fromUuid(rows.getObject("trace_id", UUID.class)),
                        rows.getString("name"),
                        rows.getString("service_name"),
                        rows.getTimestamp("start_time").toInstant()));
    }

    private static SpanRow spanRow(ResultSet rows, int index) throws SQLException {
        return new SpanRow(
                rows.getTimestamp("received_at").toInstant(),
                rows.getTimestamp("start_time").toInstant(),
                rows.getLong("span_id"),
                rows.getLong("duration_ns"),
                parentOf(rows),
                rows.getLong("resource_hash"),
                rows.getObject("trace_id", UUID.class),
                rows.getInt("flags"),
                rows.getInt("kind"),
                rows.getInt("status_code"),
                rows.getString("service_name"),
                rows.getString("name"),
                rows.getString("scope_name"),
                rows.getString("scope_version"),
                rows.getString("status_message"),
                rows.getString("trace_state"),
                rows.getString("dropped_counts"),
                rows.getString("scope_attributes"),
                rows.getString("attributes"),
                rows.getString("events"),
                rows.getString("links"));
    }

    private static Long parentOf(ResultSet rows) throws SQLException {
        long parent = rows.getLong("parent_span_id");
        return rows.wasNull() ? null : parent;
    }
}
