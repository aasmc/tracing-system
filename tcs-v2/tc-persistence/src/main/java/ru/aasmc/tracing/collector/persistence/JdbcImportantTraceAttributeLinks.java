package ru.aasmc.tracing.collector.persistence;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.aasmc.tracing.collector.domain.operation.Correlation;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/** Читает linking values живых important traces без обхода графа и без обращения к ordinary партициям. */
@Repository("importantTraceAttributeLinks")
public class JdbcImportantTraceAttributeLinks implements TraceAttributeLinks {

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcImportantTraceAttributeLinks(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Set<TraceId> tracesWith(Collection<KeyValue> values, int limit) {
        if (values.isEmpty()) {
            return Set.of();
        }
        MapSqlParameterSource parameters = new MapSqlParameterSource()
                .addValue(
                        "keys",
                        JdbcArrays.of("text", values.stream().map(KeyValue::key).toArray(String[]::new)))
                .addValue(
                        "values",
                        JdbcArrays.of(
                                "text", values.stream().map(KeyValue::value).toArray(String[]::new)))
                .addValue("limit", limit);
        return new LinkedHashSet<>(
                jdbc.query("""
                SELECT DISTINCT a.trace_id FROM tc.important_trace_attribute a
                JOIN unnest(:keys::text[], :values::text[]) AS v(key, value) ON v.key = a.key AND v.value = a.value
                ORDER BY a.trace_id LIMIT :limit
                """, parameters, (rows, index) -> TraceId.fromUuid(rows.getObject("trace_id", UUID.class))));
    }

    @Override
    public List<Correlation> valuesOf(Collection<TraceId> traces, Collection<String> keys) {
        if (traces.isEmpty() || keys.isEmpty()) {
            return List.of();
        }
        MapSqlParameterSource parameters = new MapSqlParameterSource()
                .addValue(
                        "traceIds",
                        JdbcArrays.of(
                                "uuid", traces.stream().map(TraceId::toUuid).toArray(UUID[]::new)))
                .addValue("keys", JdbcArrays.of("text", keys.toArray(String[]::new)));
        return jdbc.query(
                """
                SELECT trace_id, span_id, key, value, start_time FROM tc.important_trace_attribute
                WHERE trace_id = ANY (:traceIds) AND key = ANY (:keys)
                """,
                parameters,
                (rows, index) -> new Correlation(
                        TraceId.fromUuid(rows.getObject("trace_id", UUID.class)),
                        new SpanId(rows.getLong("span_id")),
                        rows.getString("key"),
                        rows.getString("value"),
                        rows.getTimestamp("start_time").toInstant()));
    }
}
