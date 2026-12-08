package ru.aasmc.tracing.collector.persistence;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.aasmc.tracing.collector.domain.operation.BusinessOperation;
import ru.aasmc.tracing.collector.domain.operation.Correlation;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.domain.trace.TraceSummary;

/**
 * Проекция операций. Merge сначала блокирует affected instances по возрастанию UUID, затем переносит их membership
 * и correlations в наименьший UUID с ON CONFLICT и удаляет лишние. Первичные значения пересчитываются из полного
 * набора correlations, поэтому несколько primary values сохраняются. Повтор пакета не меняет счётчиков и строк.
 */
@Repository
public class JdbcOperationProjectionRepository implements OperationProjectionRepository {

    private static final int LOCK_NAMESPACE = 0x7463_6f70;
    private static final UUID FIRST_UUID = new UUID(0, 0);
    private static final String SELECT_CHECKPOINT = """
            SELECT definition_name, definition_fingerprint, last_received_at, last_trace_id, projected_at
            FROM tc.operation_projection_checkpoint WHERE definition_name = :definition
            """;
    private static final String AFFECTED_IDS = """
            WITH criteria(key, value) AS (SELECT * FROM unnest(:keys::text[], :values::text[])),
            ids AS (
                SELECT c.operation_id AS id FROM tc.operation_correlation c
                JOIN criteria p ON p.key = c.key AND p.value = c.value
                WHERE c.definition_name = :definition
                UNION
                SELECT m.operation_id AS id FROM tc.operation_trace m WHERE m.trace_id = :trigger
            )
            SELECT i.id FROM tc.operation_instance i
            WHERE i.id = ANY (SELECT id FROM ids)
              AND i.definition_name = :definition
            ORDER BY i.id
            FOR UPDATE
            """;
    private static final String INSERT_INSTANCE = """
            INSERT INTO tc.operation_instance
                (id, definition_name, primary_values, started_at, ended_at, has_errors, truncated, updated_at)
            VALUES (:id, :definition, '[]'::jsonb, :startedAt, :endedAt, :hasErrors, :truncated, :now)
            """;
    private static final String REMAP_MEMBERS = """
            INSERT INTO tc.operation_trace (operation_id, trace_id, trace_started_at, has_errors, is_important)
            SELECT :winner, trace_id, trace_started_at, has_errors, is_important
            FROM tc.operation_trace WHERE operation_id = :loser
            ON CONFLICT (operation_id, trace_id) DO UPDATE
            SET has_errors = tc.operation_trace.has_errors OR EXCLUDED.has_errors,
                is_important = EXCLUDED.is_important
            """;
    private static final String REMAP_CORRELATIONS = """
            INSERT INTO tc.operation_correlation (operation_id, definition_name, key, value)
            SELECT :winner, definition_name, key, value FROM tc.operation_correlation WHERE operation_id = :loser
            ON CONFLICT DO NOTHING
            """;
    private static final String UPSERT_MEMBER = """
            INSERT INTO tc.operation_trace (operation_id, trace_id, trace_started_at, has_errors, is_important)
            VALUES (:operationId, :traceId, :startedAt, :hasErrors, :isImportant)
            ON CONFLICT (operation_id, trace_id) DO UPDATE
            SET trace_started_at = EXCLUDED.trace_started_at,
                has_errors = tc.operation_trace.has_errors OR EXCLUDED.has_errors,
                is_important = EXCLUDED.is_important
            """;
    private static final String UPSERT_CORRELATION = """
            INSERT INTO tc.operation_correlation (operation_id, definition_name, key, value)
            VALUES (:operationId, :definition, :key, :value)
            ON CONFLICT DO NOTHING
            """;
    private static final String PRUNE_TRUNCATED_MEMBERS = """
            DELETE FROM tc.operation_trace
            WHERE operation_id = :operationId AND NOT is_important AND trace_id <> ALL (:traceIds::uuid[])
            """;
    private static final String RECOMPUTE = """
            UPDATE tc.operation_instance i SET
                primary_values = COALESCE((
                    SELECT jsonb_agg(value ORDER BY value) FROM (
                        SELECT DISTINCT value FROM tc.operation_correlation
                        WHERE operation_id = i.id AND key = :primaryKey) distinct_values), '[]'::jsonb),
                started_at = COALESCE((
                    SELECT min(trace_started_at) FROM tc.operation_trace WHERE operation_id = i.id), i.started_at),
                ended_at = GREATEST(i.ended_at, :candidateEndedAt),
                has_errors = i.has_errors OR :candidateHasErrors,
                truncated = i.truncated OR :candidateTruncated,
                updated_at = :now
            WHERE i.id = :id
            """;
    private static final String OPERATION_BY_VALUE = """
            SELECT id, definition_name, primary_values, started_at, ended_at, has_errors, truncated
            FROM tc.operation_instance
            WHERE id = (
                SELECT operation_id FROM tc.operation_correlation
                WHERE definition_name = :definition AND key = :key AND value = :value
                ORDER BY operation_id LIMIT 1)
            """;
    private static final String OPERATION_BY_TRACE = """
            SELECT id, definition_name, primary_values, started_at, ended_at, has_errors, truncated
            FROM tc.operation_instance
            WHERE id IN (SELECT operation_id FROM tc.operation_trace WHERE trace_id = :traceId)
            ORDER BY definition_name, id
            """;
    private static final String MEMBERS = """
            SELECT trace_id FROM tc.operation_trace WHERE operation_id = :operationId ORDER BY trace_id
            """;
    private static final String IMPORTANT_CANDIDATES = """
            SELECT trace_id FROM tc.operation_trace
            WHERE NOT is_important AND trace_id > :after ORDER BY trace_id LIMIT 1000
            """;
    private static final String MARK_IMPORTANT = """
            UPDATE tc.operation_trace SET is_important = true
            WHERE NOT is_important AND trace_id = ANY (:traceIds::uuid[])
            """;
    private static final String DELETE_ORDINARY = """
            DELETE FROM tc.operation_instance i
            WHERE i.updated_at < :ordinaryCutoff
              AND NOT EXISTS (SELECT 1 FROM tc.operation_trace m WHERE m.operation_id = i.id AND m.is_important)
            """;
    private static final String IMPORTANT_OPERATION_IDS = """
            SELECT i.id FROM tc.operation_instance i
            WHERE EXISTS (SELECT 1 FROM tc.operation_trace m WHERE m.operation_id = i.id AND m.is_important)
              AND i.id > :after
            ORDER BY i.id LIMIT 1000
            """;
    private static final String DELETE_OPERATIONS_BY_ID = """
            DELETE FROM tc.operation_instance WHERE id = ANY (:ids::uuid[])
            """;

    private final NamedParameterJdbcTemplate jdbc;
    private final TraceSummaryRepository summaries;
    private final ImportantTraceMetadataRepository importantMetadata;

    public JdbcOperationProjectionRepository(
            NamedParameterJdbcTemplate jdbc,
            TraceSummaryRepository summaries,
            ImportantTraceMetadataRepository importantMetadata) {
        this.jdbc = jdbc;
        this.summaries = summaries;
        this.importantMetadata = importantMetadata;
    }

    @Override
    public Optional<ProjectionCheckpoint> checkpoint(String definitionName) {
        return jdbc
                .query(SELECT_CHECKPOINT, Map.of("definition", definitionName), (rows, index) -> {
                    Timestamp received = rows.getTimestamp("last_received_at");
                    UUID traceId = rows.getObject("last_trace_id", UUID.class);
                    return new ProjectionCheckpoint(
                            definitionName,
                            rows.getString("definition_fingerprint"),
                            received == null ? null : received.toInstant(),
                            traceId == null ? null : TraceId.fromUuid(traceId),
                            rows.getTimestamp("projected_at").toInstant());
                })
                .stream()
                .findFirst();
    }

    @Override
    public void createCheckpoint(ProjectionCheckpoint checkpoint) {
        saveCheckpoint(checkpoint);
    }

    @Override
    public void resetProjection(String definitionName, String fingerprint, Instant now) {
        jdbc.update(
                "DELETE FROM tc.operation_instance WHERE definition_name = :definition",
                Map.of("definition", definitionName));
        saveCheckpoint(new ProjectionCheckpoint(definitionName, fingerprint, null, null, now));
    }

    @Override
    public void saveCheckpoint(ProjectionCheckpoint checkpoint) {
        jdbc.update("""
                INSERT INTO tc.operation_projection_checkpoint
                    (definition_name, definition_fingerprint, last_received_at, last_trace_id, projected_at)
                VALUES (:definition, :fingerprint, :lastReceivedAt, :lastTraceId, :projectedAt)
                ON CONFLICT (definition_name) DO UPDATE SET
                    definition_fingerprint = EXCLUDED.definition_fingerprint,
                    last_received_at = EXCLUDED.last_received_at,
                    last_trace_id = EXCLUDED.last_trace_id,
                    projected_at = EXCLUDED.projected_at
                """, checkpointParameters(checkpoint));
    }

    @Override
    public int project(BusinessOperation operation, TraceId trigger, Instant now) {
        if (operation.isEmpty()) {
            return 0;
        }
        List<UUID> affected = affectedIds(operation, trigger);
        UUID winner = affected.stream().min(Comparator.naturalOrder()).orElseGet(() -> operationId(operation, trigger));
        Map<TraceId, TraceSummary> current = summaries.summaries(operation.traces()).stream()
                .collect(Collectors.toMap(TraceSummary::traceId, Function.identity()));
        if (current.isEmpty()) {
            return 0;
        }
        Map<TraceId, ImportantTraceMetadata> important = importantMetadata.unexpired(current.keySet(), now);
        Aggregate candidate = Aggregate.of(current.values(), operation.truncated());
        if (affected.isEmpty()) {
            jdbc.update(INSERT_INSTANCE, instanceParameters(winner, operation, candidate, now));
        }
        List<UUID> losers = affected.stream().filter(id -> !id.equals(winner)).toList();
        for (UUID loser : losers) {
            jdbc.update(REMAP_MEMBERS, Map.of("winner", winner, "loser", loser));
            jdbc.update(REMAP_CORRELATIONS, Map.of("winner", winner, "loser", loser));
        }
        if (!losers.isEmpty()) {
            jdbc.update("DELETE FROM tc.operation_instance WHERE id IN (:ids)", Map.of("ids", losers));
        }
        for (TraceSummary summary : current.values()) {
            jdbc.update(
                    UPSERT_MEMBER,
                    new MapSqlParameterSource()
                            .addValue("operationId", winner)
                            .addValue("traceId", summary.traceId().toUuid())
                            .addValue("startedAt", Timestamp.from(summary.start()))
                            .addValue("hasErrors", summary.errorCount() > 0)
                            .addValue("isImportant", important.containsKey(summary.traceId())));
        }
        for (Correlation correlation : operation.correlations()) {
            jdbc.update(
                    UPSERT_CORRELATION,
                    new MapSqlParameterSource()
                            .addValue("operationId", winner)
                            .addValue("definition", operation.definition().name())
                            .addValue("key", correlation.key())
                            .addValue("value", correlation.value()));
        }
        if (candidate.truncated()) {
            jdbc.update(
                    PRUNE_TRUNCATED_MEMBERS,
                    new MapSqlParameterSource()
                            .addValue("operationId", winner)
                            .addValue(
                                    "traceIds",
                                    JdbcArrays.of(
                                            "uuid",
                                            current.keySet().stream()
                                                    .map(TraceId::toUuid)
                                                    .toArray(UUID[]::new))));
        }
        jdbc.update(
                RECOMPUTE,
                new MapSqlParameterSource()
                        .addValue("id", winner)
                        .addValue("primaryKey", operation.definition().primaryKey())
                        .addValue("candidateEndedAt", Timestamp.from(candidate.endedAt()))
                        .addValue("candidateHasErrors", candidate.hasErrors())
                        .addValue("candidateTruncated", candidate.truncated())
                        .addValue("now", Timestamp.from(now)));
        return losers.size();
    }

    @Override
    public Optional<StoredOperation> findByCorrelation(String definitionName, KeyValue start) {
        return read(
                        OPERATION_BY_VALUE,
                        Map.of("definition", definitionName, "key", start.key(), "value", start.value()))
                .stream()
                .findFirst();
    }

    @Override
    public List<StoredOperation> findByTrace(TraceId traceId) {
        return read(OPERATION_BY_TRACE, Map.of("traceId", traceId.toUuid()));
    }

    @Override
    public void refreshImportantFlags(Instant now) {
        UUID after = FIRST_UUID;
        while (true) {
            List<UUID> page = jdbc.queryForList(IMPORTANT_CANDIDATES, Map.of("after", after), UUID.class);
            if (page.isEmpty()) {
                return;
            }
            Set<TraceId> live = importantMetadata
                    .unexpired(page.stream().map(TraceId::fromUuid).toList(), now)
                    .keySet();
            if (!live.isEmpty()) {
                jdbc.update(
                        MARK_IMPORTANT,
                        Map.of(
                                "traceIds",
                                JdbcArrays.of(
                                        "uuid",
                                        live.stream().map(TraceId::toUuid).toArray(UUID[]::new))));
            }
            after = page.getLast();
        }
    }

    @Override
    public int cleanup(Instant now, Duration ordinaryRetention) {
        int ordinary =
                jdbc.update(DELETE_ORDINARY, Map.of("ordinaryCutoff", Timestamp.from(now.minus(ordinaryRetention))));
        return ordinary + deleteExpiredImportant(now);
    }

    /** Удаляет important operations ограниченными keyset pages после проверки live registry каждого member. */
    private int deleteExpiredImportant(Instant now) {
        int deleted = 0;
        UUID after = FIRST_UUID;
        while (true) {
            List<UUID> page = jdbc.queryForList(IMPORTANT_OPERATION_IDS, Map.of("after", after), UUID.class);
            if (page.isEmpty()) {
                return deleted;
            }
            List<UUID> expired = new ArrayList<>();
            for (UUID operationId : page) {
                List<TraceId> members = memberIds(operationId);
                if (importantMetadata.unexpired(members, now).isEmpty()) {
                    expired.add(operationId);
                }
            }
            if (!expired.isEmpty()) {
                deleted += jdbc.update(
                        DELETE_OPERATIONS_BY_ID, Map.of("ids", JdbcArrays.of("uuid", expired.toArray(UUID[]::new))));
            }
            after = page.getLast();
        }
    }

    @Override
    public Optional<Instant> latestReceivedAt(List<String> definitionKeys) {
        Timestamp latest = jdbc.queryForObject(
                "SELECT max(received_at) FROM tc.trace_attribute WHERE key = ANY (:keys)",
                Map.of("keys", JdbcArrays.of("text", definitionKeys.toArray(String[]::new))),
                Timestamp.class);
        return Optional.ofNullable(latest).map(Timestamp::toInstant);
    }

    @Override
    public boolean tryLock(String definitionName) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("projection advisory lock requires an active transaction");
        }
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT pg_try_advisory_xact_lock(:namespace, :definition)",
                Map.of("namespace", LOCK_NAMESPACE, "definition", definitionName.hashCode()),
                Boolean.class));
    }

    private List<UUID> affectedIds(BusinessOperation operation, TraceId trigger) {
        List<Correlation> correlations = operation.correlations();
        return jdbc.queryForList(
                AFFECTED_IDS,
                new MapSqlParameterSource()
                        .addValue(
                                "keys",
                                JdbcArrays.of(
                                        "text",
                                        correlations.stream()
                                                .map(Correlation::key)
                                                .toArray(String[]::new)))
                        .addValue(
                                "values",
                                JdbcArrays.of(
                                        "text",
                                        correlations.stream()
                                                .map(Correlation::value)
                                                .toArray(String[]::new)))
                        .addValue("definition", operation.definition().name())
                        .addValue("trigger", trigger.toUuid()),
                UUID.class);
    }

    private List<StoredOperation> read(String sql, Map<String, ?> parameters) {
        return jdbc.query(
                sql,
                parameters,
                (rows, index) -> new StoredOperation(
                        rows.getObject("id", UUID.class),
                        rows.getString("definition_name"),
                        primaryValues(rows.getObject("id", UUID.class)),
                        rows.getTimestamp("started_at").toInstant(),
                        rows.getTimestamp("ended_at").toInstant(),
                        rows.getBoolean("has_errors"),
                        rows.getBoolean("truncated"),
                        Set.copyOf(memberIds(rows.getObject("id", UUID.class)))));
    }

    private List<String> primaryValues(UUID operationId) {
        return jdbc.queryForList("""
                SELECT value FROM tc.operation_instance
                CROSS JOIN LATERAL jsonb_array_elements_text(primary_values) AS values(value)
                WHERE id = :operationId ORDER BY value
                """, Map.of("operationId", operationId), String.class);
    }

    private List<TraceId> memberIds(UUID operationId) {
        return jdbc.queryForList(MEMBERS, Map.of("operationId", operationId), UUID.class).stream()
                .map(TraceId::fromUuid)
                .toList();
    }

    private static UUID operationId(BusinessOperation operation, TraceId trigger) {
        return UUID.nameUUIDFromBytes(
                (operation.definition().name() + ":" + trigger.toHex()).getBytes(StandardCharsets.UTF_8));
    }

    private static MapSqlParameterSource checkpointParameters(ProjectionCheckpoint checkpoint) {
        return new MapSqlParameterSource()
                .addValue("definition", checkpoint.definitionName())
                .addValue("fingerprint", checkpoint.fingerprint())
                .addValue(
                        "lastReceivedAt",
                        checkpoint.lastReceivedAt() == null ? null : Timestamp.from(checkpoint.lastReceivedAt()))
                .addValue(
                        "lastTraceId",
                        checkpoint.lastTraceId() == null
                                ? null
                                : checkpoint.lastTraceId().toUuid())
                .addValue("projectedAt", Timestamp.from(checkpoint.projectedAt()));
    }

    private static MapSqlParameterSource instanceParameters(
            UUID id, BusinessOperation operation, Aggregate candidate, Instant now) {
        return new MapSqlParameterSource()
                .addValue("id", id)
                .addValue("definition", operation.definition().name())
                .addValue("startedAt", Timestamp.from(candidate.startedAt()))
                .addValue("endedAt", Timestamp.from(candidate.endedAt()))
                .addValue("hasErrors", candidate.hasErrors())
                .addValue("truncated", candidate.truncated())
                .addValue("now", Timestamp.from(now));
    }

    private record Aggregate(Instant startedAt, Instant endedAt, boolean hasErrors, boolean truncated) {
        static Aggregate of(Collection<TraceSummary> summaries, boolean truncated) {
            Instant start = summaries.stream()
                    .map(TraceSummary::start)
                    .min(Comparator.naturalOrder())
                    .orElseThrow();
            Instant end = summaries.stream()
                    .map(TraceSummary::end)
                    .max(Comparator.naturalOrder())
                    .orElseThrow();
            boolean errors = summaries.stream().anyMatch(summary -> summary.errorCount() > 0);
            return new Aggregate(start, end, errors, truncated);
        }
    }
}
