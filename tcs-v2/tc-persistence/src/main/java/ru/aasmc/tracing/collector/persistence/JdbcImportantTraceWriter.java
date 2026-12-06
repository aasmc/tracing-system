package ru.aasmc.tracing.collector.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;

/**
 * JDBC-адаптер {@link ImportantTraceWriter}. Копирование читает обычные таблицы в той же транзакции, что и
 * обычная запись, поэтому текущий пакет уже виден и собирать трейс в Java не требуется. Все операторы
 * пакетные ({@code unnest} или один {@code SELECT} по массиву идентификаторов) — по одному INSERT на спан
 * не выполняется.
 */
@Repository
public class JdbcImportantTraceWriter implements ImportantTraceWriter {

    private static final String FIND_UNEXPIRED = """
            SELECT trace_id, first_received_at FROM tc.important_trace
            WHERE trace_id = ANY(:traceIds::uuid[]) AND expires_at > :now
            """;

    /**
     * Новые трейсы вставляются сразу с наибольшим сроком среди совпавших правил; существующие строки эта
     * ветка не трогает — их поля обновляет {@link #UPDATE_EXISTING}, а срок — только {@link #EXTEND_EXPIRY}
     * по реально вставленным совпадениям.
     */
    private static final String INSERT_NEW_TRACES = """
            INSERT INTO tc.important_trace
                (trace_id, first_received_at, last_received_at, expires_at, has_errors, created_at, updated_at)
            SELECT t.trace_id, t.first_received_at, t.last_received_at, t.expires_at, t.has_errors, :now, :now
            FROM unnest(:traceIds::uuid[], :firstReceivedAt::timestamptz[], :lastReceivedAt::timestamptz[],
                        :expiresAt::timestamptz[], :hasErrors::boolean[])
                 AS t(trace_id, first_received_at, last_received_at, expires_at, has_errors)
            ON CONFLICT (trace_id) DO NOTHING
            """;

    /**
     * Обновление существующих строк без срока: {@code first_received_at} только сдвигается раньше,
     * {@code last_received_at} — позже, {@code has_errors} только липнет к true. Срок здесь не меняется
     * намеренно: его продлевает только новое совпадение правила, а не повторная обработка или поздний спан.
     */
    private static final String UPDATE_EXISTING = """
            UPDATE tc.important_trace t SET
                first_received_at = LEAST(t.first_received_at, e.first_received_at),
                last_received_at = GREATEST(t.last_received_at, e.last_received_at),
                has_errors = t.has_errors OR e.has_errors,
                updated_at = :now
            FROM unnest(:traceIds::uuid[], :firstReceivedAt::timestamptz[], :lastReceivedAt::timestamptz[],
                        :hasErrors::boolean[])
                 AS e(trace_id, first_received_at, last_received_at, has_errors)
            WHERE t.trace_id = e.trace_id
            """;

    private static final String MATCH_INSERT = """
            INSERT INTO tc.important_trace_rule_match (trace_id, rule_id, rule_name, matched_at, expires_at)
            SELECT m.trace_id, m.rule_id, m.rule_name, :now, m.expires_at
            FROM unnest(:traceIds::uuid[], :ruleIds::uuid[], :ruleNames::text[], :expiresAt::timestamptz[])
                 AS m(trace_id, rule_id, rule_name, expires_at)
            ON CONFLICT DO NOTHING
            RETURNING trace_id, expires_at
            """;

    /**
     * Срок продлевается только по совпадениям, реально вставленным этим вызовом: повторное совпадение того
     * же правила или изменение его настройки задним числом срок не двигают, а новое правило — двигает к
     * наибольшему разрешённому.
     */
    private static final String EXTEND_EXPIRY = """
            UPDATE tc.important_trace t
            SET expires_at = GREATEST(t.expires_at, e.max_expires_at), updated_at = :now
            FROM (SELECT m.trace_id, MAX(m.expires_at) AS max_expires_at
                  FROM unnest(:traceIds::uuid[], :expiresAt::timestamptz[]) AS m(trace_id, expires_at)
                  GROUP BY m.trace_id) e
            WHERE t.trace_id = e.trace_id
            """;

    private static final String SPAN_COPY = """
            INSERT INTO tc.important_span (received_at, start_time, span_id, duration_ns, parent_span_id,
                                           resource_hash, trace_id, flags, kind, status_code, service_name,
                                           name, scope_name, scope_version, status_message, trace_state,
                                           dropped_counts, scope_attributes, attributes, events, links)
            SELECT s.received_at, s.start_time, s.span_id, s.duration_ns, s.parent_span_id, s.resource_hash,
                   s.trace_id, s.flags, s.kind, s.status_code, s.service_name, s.name, s.scope_name,
                   s.scope_version, s.status_message, s.trace_state, s.dropped_counts, s.scope_attributes,
                   s.attributes, s.events, s.links
            FROM tc.span s
            WHERE s.trace_id = ANY(:traceIds::uuid[])
            ON CONFLICT DO NOTHING
            """;

    private static final String ATTRIBUTE_COPY = """
            INSERT INTO tc.important_trace_attribute (received_at, start_time, span_id, trace_id, key, value)
            SELECT a.received_at, a.start_time, a.span_id, a.trace_id, a.key, a.value
            FROM tc.trace_attribute a
            WHERE a.trace_id = ANY(:traceIds::uuid[])
            ON CONFLICT DO NOTHING
            """;

    /**
     * Ресурс копируется по ссылкам из уже скопированных важных спанов (а не из текущего пакета): поздний
     * спан уже важного трейса может ссылаться на ресурс, записанный раньше. {@code last_seen_at} только
     * растёт, чтобы очистка осиротевших ресурсов не удалила свежую строку.
     */
    private static final String RESOURCE_COPY = """
            INSERT INTO tc.important_resource (resource_hash, schema_url, attributes, last_seen_at)
            SELECT r.resource_hash, r.schema_url, r.attributes, r.last_seen_at
            FROM tc.resource r
            WHERE r.resource_hash IN (
                SELECT s.resource_hash FROM tc.important_span s WHERE s.trace_id = ANY(:traceIds::uuid[]))
            ON CONFLICT (resource_hash) DO UPDATE
                SET last_seen_at = GREATEST(tc.important_resource.last_seen_at, EXCLUDED.last_seen_at)
            """;

    /**
     * Кандидаты backfill: трейс подходит, когда в живом индексе есть все пары критериев правила. Пары
     * критериев уникальны (ограничение схемы), поэтому сравнение с их числом через {@code COUNT(DISTINCT)}
     * точное. Keyset по {@code trace_id} делает проход возобновляемым без смещения OFFSET.
     */
    private static final String FIND_MATCHING_TRACES = """
            WITH criteria AS (
                SELECT key, value FROM unnest(:keys::text[], :values::text[]) AS c(key, value)
            ), matched AS (
                SELECT a.trace_id
                FROM tc.trace_attribute a
                JOIN criteria c ON a.key = c.key AND a.value = c.value
                GROUP BY a.trace_id
                HAVING COUNT(DISTINCT (a.key, a.value)) = :criteriaCount
            )
            SELECT trace_id FROM matched WHERE trace_id > :afterTraceId ORDER BY trace_id LIMIT :limit
            """;

    private static final String TRACE_STATS = """
            SELECT trace_id, MIN(received_at) AS first_at, MAX(received_at) AS last_at,
                   BOOL_OR(status_code = 2) AS has_errors
            FROM tc.span
            WHERE trace_id = ANY(:traceIds::uuid[])
            GROUP BY trace_id
            """;

    private static final String DELETE_EXPIRED = """
            DELETE FROM tc.important_trace
            WHERE trace_id IN (
                SELECT trace_id FROM tc.important_trace
                WHERE expires_at <= :now ORDER BY expires_at, trace_id LIMIT :limit)
            """;

    private static final String DELETE_ORPHANED_RESOURCES = """
            DELETE FROM tc.important_resource
            WHERE resource_hash IN (
                SELECT r.resource_hash FROM tc.important_resource r
                WHERE NOT EXISTS (SELECT 1 FROM tc.important_span s WHERE s.resource_hash = r.resource_hash)
                LIMIT :limit)
            """;

    private static final UUID FIRST_TRACE_ID = new UUID(0L, 0L);

    private final NamedParameterJdbcTemplate jdbc;
    private final OperationWorkRequestRepository workRequests;

    public JdbcImportantTraceWriter(NamedParameterJdbcTemplate jdbc, OperationWorkRequestRepository workRequests) {
        this.jdbc = jdbc;
        this.workRequests = workRequests;
    }

    @Override
    public Map<UUID, Instant> findUnexpiredTraceFirstReceived(Collection<UUID> traceIds, Instant now) {
        if (traceIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Instant> firstReceived = new HashMap<>();
        jdbc.query(
                FIND_UNEXPIRED,
                new MapSqlParameterSource()
                        .addValue("traceIds", JdbcArrays.of("uuid", traceIds.toArray()))
                        .addValue("now", Timestamp.from(now)),
                (org.springframework.jdbc.core.RowCallbackHandler) resultSet -> firstReceived.put(
                        resultSet.getObject("trace_id", UUID.class),
                        resultSet.getTimestamp("first_received_at").toInstant()));
        return firstReceived;
    }

    @Override
    public ImportantCopyResult copyImportant(List<ImportantTraceCopy> traces, Instant now) {
        if (traces.isEmpty()) {
            return ImportantCopyResult.EMPTY;
        }
        insertNewTraces(traces, now);
        updateExistingTraces(traces, now);
        List<InsertedMatch> insertedMatches = insertMatches(traces, now);
        extendExpiry(insertedMatches, now);
        UUID[] traceIds = traces.stream().map(ImportantTraceCopy::traceId).toArray(UUID[]::new);
        Map<String, ?> parameters = Map.of("traceIds", JdbcArrays.of("uuid", traceIds));
        int spansCopied = jdbc.update(SPAN_COPY, parameters);
        jdbc.update(ATTRIBUTE_COPY, parameters);
        jdbc.update(RESOURCE_COPY, parameters);
        // classification/backfill публикует новую версию после записи registry: projector и cleanup увидят её после
        // commit
        workRequests.request(Arrays.asList(traceIds), now);
        return new ImportantCopyResult(traces.size(), spansCopied);
    }

    @Override
    public List<UUID> findMatchingTraceIds(List<KeyValue> criteria, UUID afterTraceId, int limit) {
        return jdbc.queryForList(
                FIND_MATCHING_TRACES,
                new MapSqlParameterSource()
                        .addValue(
                                "keys",
                                JdbcArrays.of(
                                        "text",
                                        criteria.stream().map(KeyValue::key).toArray()))
                        .addValue(
                                "values",
                                JdbcArrays.of(
                                        "text",
                                        criteria.stream().map(KeyValue::value).toArray()))
                        .addValue("criteriaCount", criteria.size())
                        .addValue("afterTraceId", afterTraceId)
                        .addValue("limit", limit),
                UUID.class);
    }

    @Override
    public Map<UUID, TraceStats> findTraceStats(Collection<UUID> traceIds) {
        if (traceIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, TraceStats> stats = new HashMap<>();
        jdbc.query(TRACE_STATS, Map.of("traceIds", JdbcArrays.of("uuid", traceIds.toArray())), resultSet -> {
            stats.put(
                    resultSet.getObject("trace_id", UUID.class),
                    new TraceStats(
                            resultSet.getTimestamp("first_at").toInstant(),
                            resultSet.getTimestamp("last_at").toInstant(),
                            resultSet.getBoolean("has_errors")));
        });
        return stats;
    }

    @Override
    public int deleteExpired(Instant now, int limit) {
        return jdbc.update(DELETE_EXPIRED, Map.of("now", Timestamp.from(now), "limit", limit));
    }

    @Override
    public int deleteOrphanedResources(int limit) {
        return jdbc.update(DELETE_ORPHANED_RESOURCES, Map.of("limit", limit));
    }

    /**
     * Вставка новых трейсов: сюда идут только трейсы с совпадениями (уже важные без новых совпадений
     * обновляет {@link #UPDATE_EXISTING}), поэтому срок в INSERT-ветке всегда задан.
     */
    private void insertNewTraces(List<ImportantTraceCopy> traces, Instant now) {
        List<ImportantTraceCopy> withMatches =
                traces.stream().filter(trace -> !trace.matches().isEmpty()).toList();
        if (withMatches.isEmpty()) {
            return;
        }
        jdbc.update(
                INSERT_NEW_TRACES,
                new JdbcColumns<>(withMatches)
                        .add("traceIds", "uuid", ImportantTraceCopy::traceId)
                        .add("firstReceivedAt", "timestamptz", row -> UtcTimestampFormat.at(row.firstReceivedAt()))
                        .add("lastReceivedAt", "timestamptz", row -> UtcTimestampFormat.at(row.lastReceivedAt()))
                        .add("expiresAt", "timestamptz", JdbcImportantTraceWriter::maxMatchExpiry)
                        .add("hasErrors", "boolean", ImportantTraceCopy::hasErrors)
                        .addValue("now", Timestamp.from(now))
                        .parameters());
    }

    private void updateExistingTraces(List<ImportantTraceCopy> traces, Instant now) {
        jdbc.update(
                UPDATE_EXISTING,
                new JdbcColumns<>(traces)
                        .add("traceIds", "uuid", ImportantTraceCopy::traceId)
                        .add("firstReceivedAt", "timestamptz", row -> UtcTimestampFormat.at(row.firstReceivedAt()))
                        .add("lastReceivedAt", "timestamptz", row -> UtcTimestampFormat.at(row.lastReceivedAt()))
                        .add("hasErrors", "boolean", ImportantTraceCopy::hasErrors)
                        .addValue("now", Timestamp.from(now))
                        .parameters());
    }

    private List<InsertedMatch> insertMatches(List<ImportantTraceCopy> traces, Instant now) {
        List<MatchRow> matches = traces.stream()
                .flatMap(trace -> trace.matches().stream().map(match -> new MatchRow(trace.traceId(), match)))
                .toList();
        if (matches.isEmpty()) {
            return List.of();
        }
        return jdbc.query(
                MATCH_INSERT,
                new JdbcColumns<>(matches)
                        .add("traceIds", "uuid", MatchRow::traceId)
                        .add("ruleIds", "uuid", row -> row.match().ruleId())
                        .add("ruleNames", "text", row -> row.match().ruleName())
                        .add(
                                "expiresAt",
                                "timestamptz",
                                row -> UtcTimestampFormat.at(row.match().expiresAt()))
                        .addValue("now", Timestamp.from(now))
                        .parameters(),
                (resultSet, rowNum) -> new InsertedMatch(
                        resultSet.getObject("trace_id", UUID.class),
                        resultSet.getTimestamp("expires_at").toInstant()));
    }

    private void extendExpiry(List<InsertedMatch> insertedMatches, Instant now) {
        if (insertedMatches.isEmpty()) {
            return;
        }
        jdbc.update(
                EXTEND_EXPIRY,
                new JdbcColumns<>(insertedMatches)
                        .add("traceIds", "uuid", InsertedMatch::traceId)
                        .add("expiresAt", "timestamptz", row -> UtcTimestampFormat.at(row.expiresAt()))
                        .addValue("now", Timestamp.from(now))
                        .parameters());
    }

    /** Наибольший срок среди совпавших правил трейса; у нового трейса совпадение есть всегда. */
    private static String maxMatchExpiry(ImportantTraceCopy trace) {
        return trace.matches().stream()
                .map(match -> UtcTimestampFormat.at(match.expiresAt()))
                .max(String::compareTo)
                .orElseThrow(() -> new IllegalArgumentException("new important trace requires a rule match"));
    }

    private record MatchRow(UUID traceId, ImportantTraceCopy.RuleMatch match) {}

    private record InsertedMatch(UUID traceId, Instant expiresAt) {}
}
