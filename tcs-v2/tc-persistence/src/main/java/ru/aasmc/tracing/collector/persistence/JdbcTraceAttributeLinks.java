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

/**
 * JDBC-адаптер {@link TraceAttributeLinks}: поиск корреляций по индексу атрибутов трейсов.
 *
 * <p>Запросы. {@code tracesWith}: {@code JOIN unnest(:keys::text[], :values::text[]) AS v(key, value)} — тот же
 * приём «таблицы из параметров», что и в поиске по атрибутам: пары «ключ-значение» приезжают двумя массивами
 * одним оператором. {@code SELECT DISTINCT a.trace_id ORDER BY a.trace_id LIMIT :limit} при переполнении
 * возвращает наименьшие идентификаторы трейсов, поэтому обход графа бизнес-операции детерминирован. {@code
 * valuesOf} связывает массивы через {@code = ANY (:traceIds)} и {@code = ANY (:keys)}: драйвер передаёт массив
 * одним параметром, и обе колонки обслуживаются индексом {@code (trace_id, key)}.
 *
 * <p>Ни один из запросов не имеет границы по времени приёма, поэтому каждый сканирует индекс всех хранимых
 * партиций (примерно одно окно хранения). С префиксом {@code (key, value)} индекса это дёшево, но добавлять такие
 * границы не следует: значение корреляции могло быть записано в любой момент окна.
 */
@Repository
public class JdbcTraceAttributeLinks implements TraceAttributeLinks {

    private static final String TRACES_WITH = """
            SELECT DISTINCT a.trace_id
            FROM tc.trace_attribute a
            JOIN unnest(:keys::text[], :values::text[]) AS v(key, value) ON v.key = a.key AND v.value = a.value
            ORDER BY a.trace_id
            LIMIT :limit
            """;

    private static final String VALUES_OF = """
            SELECT trace_id, span_id, key, value, start_time
            FROM tc.trace_attribute
            WHERE trace_id = ANY (:traceIds) AND key = ANY (:keys)
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcTraceAttributeLinks(NamedParameterJdbcTemplate jdbc) {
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
        return new LinkedHashSet<>(jdbc.query(
                TRACES_WITH, parameters, (rows, index) -> TraceId.fromUuid(rows.getObject("trace_id", UUID.class))));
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
                VALUES_OF,
                parameters,
                (rows, index) -> new Correlation(
                        TraceId.fromUuid(rows.getObject("trace_id", UUID.class)),
                        new SpanId(rows.getLong("span_id")),
                        rows.getString("key"),
                        rows.getString("value"),
                        rows.getTimestamp("start_time").toInstant()));
    }
}
