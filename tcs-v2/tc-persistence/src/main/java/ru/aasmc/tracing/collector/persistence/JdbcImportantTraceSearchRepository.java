package ru.aasmc.tracing.collector.persistence;

import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * Important search использует registry для expiry/rule/errors/времени и important attribute index для AND. Пустой
 * список criteria не обращается к атрибутам. Две статические формы запроса реализуют keyset по trace ID DESC без
 * OFFSET и без чтения ordinary партиций.
 */
@Repository
public class JdbcImportantTraceSearchRepository implements ImportantTraceSearchRepository {

    private static final String FIRST_PAGE = """
            WITH criteria(key, value) AS (SELECT * FROM unnest(:keys::text[], :values::text[]))
            SELECT t.trace_id
            FROM tc.important_trace t
            WHERE t.expires_at > :now
              AND t.first_received_at >= :from AND t.first_received_at < :to
              AND (CAST(:ruleId AS uuid) IS NULL OR EXISTS (
                  SELECT 1 FROM tc.important_trace_rule_match m
                  WHERE m.trace_id = t.trace_id AND m.rule_id = CAST(:ruleId AS uuid)))
              AND (NOT :errorsOnly OR t.has_errors)
              AND (:criteriaCount = 0 OR EXISTS (
                  SELECT 1 FROM tc.important_trace_attribute a
                  JOIN criteria c ON c.key = a.key AND c.value = a.value
                  WHERE a.trace_id = t.trace_id
                  GROUP BY a.trace_id
                  HAVING count(DISTINCT (a.key, a.value)) = :criteriaCount))
            ORDER BY t.trace_id DESC
            LIMIT :limit
            """;

    private static final String NEXT_PAGE = """
            WITH criteria(key, value) AS (SELECT * FROM unnest(:keys::text[], :values::text[]))
            SELECT t.trace_id
            FROM tc.important_trace t
            WHERE t.expires_at > :now
              AND t.first_received_at >= :from AND t.first_received_at < :to
              AND (CAST(:ruleId AS uuid) IS NULL OR EXISTS (
                  SELECT 1 FROM tc.important_trace_rule_match m
                  WHERE m.trace_id = t.trace_id AND m.rule_id = CAST(:ruleId AS uuid)))
              AND (NOT :errorsOnly OR t.has_errors)
              AND (:criteriaCount = 0 OR EXISTS (
                  SELECT 1 FROM tc.important_trace_attribute a
                  JOIN criteria c ON c.key = a.key AND c.value = a.value
                  WHERE a.trace_id = t.trace_id
                  GROUP BY a.trace_id
                  HAVING count(DISTINCT (a.key, a.value)) = :criteriaCount))
              AND t.trace_id < :cursorTraceId
            ORDER BY t.trace_id DESC
            LIMIT :limit
            """;

    private static final String STATS = """
            SELECT count(*) AS total, count(*) FILTER (WHERE t.has_errors) AS errors
            FROM tc.important_trace t
            WHERE t.expires_at > :now
              AND t.first_received_at >= :from AND t.first_received_at < :to
              AND (CAST(:ruleId AS uuid) IS NULL OR EXISTS (
                  SELECT 1 FROM tc.important_trace_rule_match m
                  WHERE m.trace_id = t.trace_id AND m.rule_id = CAST(:ruleId AS uuid)))
              AND (NOT :errorsOnly OR t.has_errors)
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcImportantTraceSearchRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<TraceId> search(ImportantTraceFilter filter, Instant now, TraceId afterTraceId, int limit) {
        MapSqlParameterSource parameters = parameters(filter, now)
                .addValue("criteriaCount", filter.criteria().size())
                .addValue("limit", limit);
        String sql = FIRST_PAGE;
        if (afterTraceId != null) {
            sql = NEXT_PAGE;
            parameters.addValue("cursorTraceId", afterTraceId.toUuid());
        }
        return jdbc.query(sql, parameters, (rows, index) -> TraceId.fromUuid(rows.getObject("trace_id", UUID.class)));
    }

    @Override
    public ImportantTraceStats stats(ImportantTraceStatsFilter filter, Instant now) {
        MapSqlParameterSource parameters = new MapSqlParameterSource()
                .addValue("from", Timestamp.from(filter.from()))
                .addValue("to", Timestamp.from(filter.to()))
                .addValue("now", Timestamp.from(now))
                .addValue("ruleId", filter.ruleId(), Types.OTHER)
                .addValue("errorsOnly", filter.errorsOnly());
        return Objects.requireNonNull(
                jdbc.queryForObject(
                        STATS,
                        parameters,
                        (rows, index) -> new ImportantTraceStats(rows.getLong("total"), rows.getLong("errors"))),
                "important stats returned no row");
    }

    private static MapSqlParameterSource parameters(ImportantTraceFilter filter, Instant now) {
        List<KeyValue> criteria = filter.criteria().stream().distinct().toList();
        return new MapSqlParameterSource()
                .addValue(
                        "keys",
                        JdbcArrays.of(
                                "text", criteria.stream().map(KeyValue::key).toArray(String[]::new)))
                .addValue(
                        "values",
                        JdbcArrays.of(
                                "text", criteria.stream().map(KeyValue::value).toArray(String[]::new)))
                .addValue("from", Timestamp.from(filter.from()))
                .addValue("to", Timestamp.from(filter.to()))
                .addValue("now", Timestamp.from(now))
                .addValue("ruleId", filter.ruleId(), Types.OTHER)
                .addValue("errorsOnly", filter.errorsOnly());
    }
}
