package ru.aasmc.tracing.collector.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * JDBC-адаптер {@link AttributeSearchRepository}. Запрос — тот самый, под который закреплены планы поиска: один
 * диапазонный проход по индексу {@code (key, value)} на каждый критерий, граница по времени приёма, отсекающая
 * партиции, группировка по трейсу с наименьшим временем начала подошедшего спана как ключом сортировки.
 *
 * <p>CTE {@code criteria} — «таблица из параметров»: два параллельных массива {@code text[]} (ключи и значения)
 * разворачиваются {@code unnest} в набор строк. Так список пар передаётся через JDBC одним оператором, и
 * планировщик получает явный источник строк для join'а — без сборки SQL конкатенацией.
 *
 * <p>Конъюнкция критериев по разным спанам одного трейса реализована группировкой: join
 * {@code a JOIN criteria c ON c.key = a.key AND c.value = a.value} оставляет спаны, подошедшие хотя бы под один
 * критерий, а {@code GROUP BY a.trace_id HAVING count(DISTINCT (a.key, a.value)) = :criteriaCount} пропускает
 * только трейсы, покрывшие все критерии. {@code min(a.start_time)} — ключ сортировки страницы.
 *
 * <p>Граница {@code a.received_at >= :receivedFrom} отсекает партиции: спан принят не раньше, чем начался (с
 * точностью до расхождения часов между продюсером и брокером), поэтому более старые партиции не читаются.
 * Тонкость: со связанными параметрами значения неизвестны на этапе планирования, поэтому отсечение происходит
 * при исполнении (executor-time pruning), а не при построении плана.
 *
 * <p>Keyset-пагинация: сравнение кортежей
 * {@code (matched_at, trace_id) &lt; (:cursorMatchedAt, :cursorTraceId)} обслуживается той же сортировкой, что и
 * {@code ORDER BY matched_at DESC, trace_id DESC}, и в отличие от OFFSET стабильно при параллельных вставках —
 * страницы не «плывут». {@code trace_id} — тай-брейк уникальности: время совпадения может совпасть у разных
 * трейсов.
 *
 * <p>Две страницы — две статические константы, а не конкатенация строк: SQL каждой виден целиком, проверяется
 * компилятором текстовых блоков и закреплён тестом плана; сборка по кусочкам легко ломает и то и другое.
 */
@Repository
public class JdbcAttributeSearchRepository implements AttributeSearchRepository {

    static final String FIRST_PAGE = """
            WITH criteria(key, value) AS (SELECT * FROM unnest(:keys::text[], :values::text[])),
            matches AS (
                SELECT a.trace_id, min(a.start_time) AS matched_at
                FROM tc.trace_attribute a
                JOIN criteria c ON c.key = a.key AND c.value = a.value
                WHERE a.received_at >= :receivedFrom
                  AND a.start_time >= :from
                  AND a.start_time < :to
                GROUP BY a.trace_id
                HAVING count(DISTINCT (a.key, a.value)) = :criteriaCount
            )
            SELECT trace_id, matched_at
            FROM matches
            ORDER BY matched_at DESC, trace_id DESC
            LIMIT :limit
            """;

    static final String NEXT_PAGE = """
            WITH criteria(key, value) AS (SELECT * FROM unnest(:keys::text[], :values::text[])),
            matches AS (
                SELECT a.trace_id, min(a.start_time) AS matched_at
                FROM tc.trace_attribute a
                JOIN criteria c ON c.key = a.key AND c.value = a.value
                WHERE a.received_at >= :receivedFrom
                  AND a.start_time >= :from
                  AND a.start_time < :to
                GROUP BY a.trace_id
                HAVING count(DISTINCT (a.key, a.value)) = :criteriaCount
            )
            SELECT trace_id, matched_at
            FROM matches
            WHERE (matched_at, trace_id) < (:cursorMatchedAt, :cursorTraceId)
            ORDER BY matched_at DESC, trace_id DESC
            LIMIT :limit
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcAttributeSearchRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<TraceMatch> matchingTraces(
            Collection<KeyValue> criteria, Instant receivedFrom, Instant from, Instant to, int limit) {
        return jdbc.query(
                FIRST_PAGE, parameters(criteria, receivedFrom, from, to, limit), (rows, index) -> match(rows));
    }

    @Override
    public List<TraceMatch> matchingTraces(
            Collection<KeyValue> criteria,
            Instant receivedFrom,
            Instant from,
            Instant to,
            SearchCursor cursor,
            int limit) {
        MapSqlParameterSource parameters = parameters(criteria, receivedFrom, from, to, limit)
                .addValue("cursorMatchedAt", Timestamp.from(cursor.matchedAt()))
                .addValue("cursorTraceId", cursor.traceId().toUuid());
        return jdbc.query(NEXT_PAGE, parameters, (rows, index) -> match(rows));
    }

    private static MapSqlParameterSource parameters(
            Collection<KeyValue> criteria, Instant receivedFrom, Instant from, Instant to, int limit) {
        // повторяющиеся критерии считаются один раз
        List<KeyValue> distinct = criteria.stream().distinct().toList();
        return new MapSqlParameterSource()
                .addValue(
                        "keys",
                        JdbcArrays.of(
                                "text", distinct.stream().map(KeyValue::key).toArray(String[]::new)))
                .addValue(
                        "values",
                        JdbcArrays.of(
                                "text", distinct.stream().map(KeyValue::value).toArray(String[]::new)))
                .addValue("receivedFrom", Timestamp.from(receivedFrom))
                .addValue("from", Timestamp.from(from))
                .addValue("to", Timestamp.from(to))
                .addValue("criteriaCount", distinct.size())
                .addValue("limit", limit);
    }

    private static TraceMatch match(ResultSet rows) throws SQLException {
        return new TraceMatch(
                TraceId.fromUuid(rows.getObject("trace_id", UUID.class)),
                rows.getTimestamp("matched_at").toInstant());
    }
}
