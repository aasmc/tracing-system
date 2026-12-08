package ru.aasmc.tracing.collector.persistence;

import java.sql.Timestamp;
import java.sql.Types;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;

/**
 * Статические аналитические запросы без обхода графа. CTE {@code matched} собирает AND критериев по разным spans;
 * повторяющиеся pairs и spans не увеличивают счёт благодаря {@code count(DISTINCT (key,value))} и последующей
 * свёртке по trace ID. Пустой список критериев отключает только join к matched, сохраняя фактические границы времени.
 *
 * <p>Trace scalar сначала вычисляет {@code bool_or(status_code=2)} на каждом трейсе. Operation scalar использует
 * только A5 projection: без критериев операция попадает по {@code started_at}, с критериями — если они совпали хотя
 * бы у одного member. Группы сначала дедуплицируют {@code (entity ID,value)}, поэтому multi-value сущность даёт по
 * одному голосу в каждой своей группе. {@code LIMIT 21} одновременно ограничивает чтение и обнаруживает overflow.
 */
@Repository
public class JdbcAnalyticsRepository implements AnalyticsRepository {

    static final String TRACE_SCALAR = """
            WITH criteria(key, value) AS (SELECT * FROM unnest(:keys::text[], :values::text[])),
            matched AS (
                SELECT a.trace_id
                FROM tc.trace_attribute a
                JOIN criteria c ON c.key = a.key AND c.value = a.value
                WHERE a.received_at >= :receivedFrom AND a.start_time >= :from AND a.start_time < :to
                GROUP BY a.trace_id
                HAVING count(DISTINCT (a.key, a.value)) = :criteriaCount
            ), trace_ids AS (
                SELECT s.trace_id, bool_or(s.status_code = 2) AS has_errors
                FROM tc.span s
                WHERE s.received_at >= :receivedFrom AND s.start_time >= :from AND s.start_time < :to
                  AND (:criteriaCount = 0 OR EXISTS (
                      SELECT 1 FROM matched m WHERE m.trace_id = s.trace_id))
                GROUP BY s.trace_id
            )
            SELECT count(*) AS count, count(*) FILTER (WHERE has_errors) AS error_count
            FROM trace_ids
            """;

    static final String TRACE_GROUPS = """
            WITH criteria(key, value) AS (SELECT * FROM unnest(:keys::text[], :values::text[])),
            matched AS (
                SELECT a.trace_id
                FROM tc.trace_attribute a
                JOIN criteria c ON c.key = a.key AND c.value = a.value
                WHERE a.received_at >= :receivedFrom AND a.start_time >= :from AND a.start_time < :to
                GROUP BY a.trace_id
                HAVING count(DISTINCT (a.key, a.value)) = :criteriaCount
            ), trace_ids AS (
                SELECT s.trace_id, bool_or(s.status_code = 2) AS has_errors
                FROM tc.span s
                WHERE s.received_at >= :receivedFrom AND s.start_time >= :from AND s.start_time < :to
                  AND (:criteriaCount = 0 OR EXISTS (
                      SELECT 1 FROM matched m WHERE m.trace_id = s.trace_id))
                GROUP BY s.trace_id
            ), distinct_values AS (
                SELECT DISTINCT t.trace_id, g.value, t.has_errors
                FROM trace_ids t
                JOIN tc.trace_attribute g ON g.trace_id = t.trace_id AND g.key = :groupByKey
                WHERE g.received_at >= :receivedFrom AND g.start_time >= :from AND g.start_time < :to
            )
            SELECT value, count(*) AS count, count(*) FILTER (WHERE has_errors) AS error_count
            FROM distinct_values
            GROUP BY value
            ORDER BY count DESC, value
            LIMIT 21
            """;

    static final String OPERATION_SCALAR = """
            WITH criteria(key, value) AS (SELECT * FROM unnest(:keys::text[], :values::text[])),
            matched AS (
                SELECT a.trace_id
                FROM tc.trace_attribute a
                JOIN criteria c ON c.key = a.key AND c.value = a.value
                WHERE a.received_at >= :receivedFrom AND a.start_time >= :from AND a.start_time < :to
                GROUP BY a.trace_id
                HAVING count(DISTINCT (a.key, a.value)) = :criteriaCount
            ), operation_ids AS (
                SELECT i.id, i.has_errors
                FROM tc.operation_instance i
                WHERE (CAST(:definition AS text) IS NULL OR i.definition_name = CAST(:definition AS text))
                  AND ((:criteriaCount = 0 AND i.started_at >= :from AND i.started_at < :to)
                       OR (:criteriaCount > 0 AND EXISTS (
                           SELECT 1 FROM tc.operation_trace member
                           JOIN matched m ON m.trace_id = member.trace_id
                           WHERE member.operation_id = i.id)))
            )
            SELECT count(*) AS count, count(*) FILTER (WHERE has_errors) AS error_count
            FROM operation_ids
            """;

    static final String OPERATION_GROUPS = """
            WITH criteria(key, value) AS (SELECT * FROM unnest(:keys::text[], :values::text[])),
            matched AS (
                SELECT a.trace_id
                FROM tc.trace_attribute a
                JOIN criteria c ON c.key = a.key AND c.value = a.value
                WHERE a.received_at >= :receivedFrom AND a.start_time >= :from AND a.start_time < :to
                GROUP BY a.trace_id
                HAVING count(DISTINCT (a.key, a.value)) = :criteriaCount
            ), operation_ids AS (
                SELECT i.id, i.has_errors
                FROM tc.operation_instance i
                WHERE (CAST(:definition AS text) IS NULL OR i.definition_name = CAST(:definition AS text))
                  AND ((:criteriaCount = 0 AND i.started_at >= :from AND i.started_at < :to)
                       OR (:criteriaCount > 0 AND EXISTS (
                           SELECT 1 FROM tc.operation_trace member
                           JOIN matched m ON m.trace_id = member.trace_id
                           WHERE member.operation_id = i.id)))
            ), distinct_values AS (
                SELECT DISTINCT o.id, g.value, o.has_errors
                FROM operation_ids o
                JOIN tc.operation_trace member ON member.operation_id = o.id
                JOIN tc.trace_attribute g ON g.trace_id = member.trace_id AND g.key = :groupByKey
                WHERE g.received_at >= :receivedFrom AND g.start_time >= :from AND g.start_time < :to
            )
            SELECT value, count(*) AS count, count(*) FILTER (WHERE has_errors) AS error_count
            FROM distinct_values
            GROUP BY value
            ORDER BY count DESC, value
            LIMIT 21
            """;

    private static final String OPERATION_MEMBERS = """
            SELECT i.id AS operation_id, i.has_errors, member.trace_id
            FROM tc.operation_instance i
            JOIN tc.operation_trace member ON member.operation_id = i.id
            WHERE (CAST(:definition AS text) IS NULL OR i.definition_name = CAST(:definition AS text))
              AND i.started_at >= :from AND i.started_at < :to
            """;

    private static final String OPERATION_SCALAR_FOR_TRACES = """
            SELECT count(*) AS count, count(*) FILTER (WHERE i.has_errors) AS error_count
            FROM tc.operation_instance i
            WHERE (CAST(:definition AS text) IS NULL OR i.definition_name = CAST(:definition AS text))
              AND EXISTS (
                  SELECT 1 FROM tc.operation_trace member
                  JOIN unnest(:traceIds::uuid[]) AS matched(trace_id) ON matched.trace_id = member.trace_id
                  WHERE member.operation_id = i.id)
            """;

    private static final String OPERATION_MEMBERS_FOR_TRACES = """
            SELECT i.id AS operation_id, i.has_errors, member.trace_id
            FROM tc.operation_instance i
            JOIN tc.operation_trace member ON member.operation_id = i.id
            JOIN unnest(:traceIds::uuid[]) AS matched(trace_id) ON matched.trace_id = member.trace_id
            WHERE (CAST(:definition AS text) IS NULL OR i.definition_name = CAST(:definition AS text))
            """;

    private static final String ATTRIBUTE_VALUES = """
            SELECT DISTINCT a.value
            FROM tc.trace_attribute a
            WHERE a.key = :key AND (:prefix = '' OR starts_with(a.value, :prefix))
            ORDER BY a.value
            LIMIT :limit
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcAnalyticsRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public AnalyticsAggregate traces(AnalyticsWindow window, List<KeyValue> criteria) {
        return aggregate(TRACE_SCALAR, parameters(window, criteria));
    }

    @Override
    public List<AnalyticsGroup> traceGroups(AnalyticsWindow window, List<KeyValue> criteria, String groupByKey) {
        return groups(TRACE_GROUPS, parameters(window, criteria).addValue("groupByKey", groupByKey));
    }

    @Override
    public AnalyticsAggregate operations(
            AnalyticsWindow window, List<KeyValue> criteria, @Nullable String definitionName) {
        return aggregate(OPERATION_SCALAR, operationParameters(window, criteria, definitionName));
    }

    @Override
    public List<AnalyticsGroup> operationGroups(
            AnalyticsWindow window, List<KeyValue> criteria, @Nullable String definitionName, String groupByKey) {
        return groups(
                OPERATION_GROUPS,
                operationParameters(window, criteria, definitionName).addValue("groupByKey", groupByKey));
    }

    /** Возвращает membership операций в окне для группировки по внешним attribute values. */
    public List<OperationMember> operationMembers(AnalyticsWindow window, @Nullable String definitionName) {
        return jdbc.query(
                OPERATION_MEMBERS,
                operationParameters(window, List.of(), definitionName),
                (rows, index) -> new OperationMember(
                        rows.getObject("operation_id", UUID.class),
                        rows.getObject("trace_id", UUID.class),
                        rows.getBoolean("has_errors")));
    }

    /** Считает projection только для заранее найденных member trace IDs; ordinary attributes в SQL не нужны. */
    public AnalyticsAggregate operationsForTraces(@Nullable String definitionName, Collection<UUID> traceIds) {
        if (traceIds.isEmpty()) {
            return new AnalyticsAggregate(0, 0);
        }
        return aggregate(OPERATION_SCALAR_FOR_TRACES, traceParameters(definitionName, traceIds));
    }

    /** Возвращает membership и признак ошибки operation для группировки по внешним attribute values. */
    public List<OperationMember> operationMembersForTraces(@Nullable String definitionName, Collection<UUID> traceIds) {
        if (traceIds.isEmpty()) {
            return List.of();
        }
        return jdbc.query(
                OPERATION_MEMBERS_FOR_TRACES,
                traceParameters(definitionName, traceIds),
                (rows, index) -> new OperationMember(
                        rows.getObject("operation_id", UUID.class),
                        rows.getObject("trace_id", UUID.class),
                        rows.getBoolean("has_errors")));
    }

    @Override
    public List<String> attributeValues(String key, String prefix, int limit) {
        return jdbc.queryForList(
                ATTRIBUTE_VALUES, java.util.Map.of("key", key, "prefix", prefix, "limit", limit), String.class);
    }

    private AnalyticsAggregate aggregate(String sql, MapSqlParameterSource parameters) {
        return Objects.requireNonNull(
                jdbc.queryForObject(
                        sql,
                        parameters,
                        (rows, index) -> new AnalyticsAggregate(rows.getLong("count"), rows.getLong("error_count"))),
                "analytics aggregate returned no row");
    }

    private List<AnalyticsGroup> groups(String sql, MapSqlParameterSource parameters) {
        return jdbc.query(
                sql,
                parameters,
                (rows, index) -> new AnalyticsGroup(
                        rows.getString("value"), rows.getLong("count"), rows.getLong("error_count")));
    }

    private static MapSqlParameterSource operationParameters(
            AnalyticsWindow window, List<KeyValue> criteria, @Nullable String definitionName) {
        return parameters(window, criteria).addValue("definition", definitionName, Types.VARCHAR);
    }

    private static MapSqlParameterSource traceParameters(@Nullable String definitionName, Collection<UUID> traceIds) {
        return new MapSqlParameterSource()
                .addValue("definition", definitionName, Types.VARCHAR)
                .addValue("traceIds", JdbcArrays.of("uuid", traceIds.toArray(UUID[]::new)));
    }

    private static MapSqlParameterSource parameters(AnalyticsWindow window, List<KeyValue> criteria) {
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
                .addValue("criteriaCount", distinct.size())
                .addValue("receivedFrom", Timestamp.from(window.receivedFrom()))
                .addValue("from", Timestamp.from(window.from()))
                .addValue("to", Timestamp.from(window.to()));
    }

    /** Membership операции, используемый composite analytics при внешнем разрешении критериев. */
    public record OperationMember(UUID operationId, UUID traceId, boolean hasErrors) {}
}
