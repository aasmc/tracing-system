package ru.aasmc.tracing.collector.persistence;

import java.sql.Array;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.domain.trace.TraceSummary;

/**
 * JDBC-адаптер {@link TraceSummaryRepository}: один группирующий запрос по спанам всех запрошенных трейсов,
 * повторяющий правила сводки домена (корень — самый ранний спан без родителя, при равенстве времён — с меньшим
 * идентификатором в беззнаковом порядке; если такого спана нет, корнем становится самый ранний спан).
 *
 * <p>Агрегатные приёмы запроса. {@code count(*) FILTER (WHERE status_code = 2)} считает ошибки без отдельного
 * прохода. {@code (array_agg(x ORDER BY …))[1]} — top-1 на группу без оконных функций и второго сканирования:
 * массив агрегируется уже в нужном порядке, и берётся первый элемент. Правило корня закодировано в этом
 * ORDER BY: {@code parent_span_id IS NOT NULL} ставит безродительские спаны первыми ({@code false} идёт раньше
 * {@code true}), затем {@code start_time}, затем {@code (span_id &lt; 0), span_id} — эмуляция беззнакового
 * сравнения над знаковым bigint (отрицательные значения — старшая половина беззнакового диапазона), совпадающая
 * с порядком идентификаторов спанов в домене. {@code max(start_time + make_interval(secs => duration_ns / 1e9))}
 * переводит наносекундную длительность в интервал и даёт конец трейса; {@code bool_or(parent_span_id IS NULL)} —
 * признак того, что корневой спан найден.
 */
@Repository
public class JdbcTraceSummaryRepository implements TraceSummaryRepository {

    private static final String SUMMARIES = """
            SELECT trace_id,
                   count(*)                                                   AS span_count,
                   count(*) FILTER (WHERE status_code = 2)                    AS error_count,
                   min(start_time)                                            AS start_time,
                   max(start_time + make_interval(secs => duration_ns / 1e9)) AS end_time,
                   array_agg(DISTINCT service_name ORDER BY service_name)     AS service_names,
                   bool_or(parent_span_id IS NULL)                            AS root_span_found,
                   (array_agg(service_name ORDER BY parent_span_id IS NOT NULL, start_time, (span_id < 0), span_id))[1]
                                                                              AS root_service_name,
                   (array_agg(name ORDER BY parent_span_id IS NOT NULL, start_time, (span_id < 0), span_id))[1]
                                                                              AS root_span_name
            FROM tc.span
            WHERE trace_id = ANY (:traceIds)
            GROUP BY trace_id
            """;

    static final RowMapper<TraceSummary> SUMMARY_ROW = JdbcTraceSummaryRepository::mapSummary;

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcTraceSummaryRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<TraceSummary> summaries(Collection<TraceId> traceIds) {
        if (traceIds.isEmpty()) {
            return List.of();
        }
        UUID[] values = traceIds.stream().map(TraceId::toUuid).toArray(UUID[]::new);
        return jdbc.query(
                SUMMARIES,
                new MapSqlParameterSource().addValue("traceIds", JdbcArrays.of("uuid", values)),
                SUMMARY_ROW);
    }

    private static TraceSummary mapSummary(java.sql.ResultSet rows, int index) throws SQLException {
        return new TraceSummary(
                TraceId.fromUuid(rows.getObject("trace_id", UUID.class)),
                rows.getString("root_service_name"),
                rows.getString("root_span_name"),
                rows.getBoolean("root_span_found"),
                rows.getTimestamp("start_time").toInstant(),
                rows.getTimestamp("end_time").toInstant(),
                rows.getInt("span_count"),
                rows.getInt("error_count"),
                serviceNames(rows.getArray("service_names")));
    }

    private static SortedSet<String> serviceNames(Array array) throws SQLException {
        return new TreeSet<>(List.of((String[]) array.getArray()));
    }
}
