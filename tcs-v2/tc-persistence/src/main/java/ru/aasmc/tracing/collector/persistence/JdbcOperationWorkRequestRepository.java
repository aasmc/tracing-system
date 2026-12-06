package ru.aasmc.tracing.collector.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/** Pending не упорядочена по received_at: выбираются все request_version, превышающие processed_version. */
@Repository
public class JdbcOperationWorkRequestRepository implements OperationWorkRequestRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcOperationWorkRequestRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void request(Collection<UUID> traceIds, Instant now) {
        if (traceIds.isEmpty()) {
            return;
        }
        jdbc.update(
                """
                INSERT INTO tc.operation_work_request
                    (trace_id, request_version, processed_version, last_requested_at)
                SELECT trace_id, 1, NULL, :now FROM unnest(:traceIds::uuid[]) AS traces(trace_id)
                ON CONFLICT (trace_id) DO UPDATE SET
                    request_version = operation_work_request.request_version + 1,
                    last_requested_at = EXCLUDED.last_requested_at
                """,
                new org.springframework.jdbc.core.namedparam.MapSqlParameterSource()
                        .addValue("traceIds", JdbcArrays.of("uuid", traceIds.toArray(UUID[]::new)))
                        .addValue("now", Timestamp.from(now)));
    }

    @Override
    public List<OperationWorkRequest> nextPending(int limit) {
        return jdbc.query(
                """
                SELECT trace_id, request_version, last_requested_at FROM tc.operation_work_request
                WHERE processed_version IS NULL OR processed_version < request_version
                ORDER BY trace_id
                LIMIT :limit
                """,
                java.util.Map.of("limit", limit),
                (rows, index) -> new OperationWorkRequest(
                        TraceId.fromUuid(rows.getObject("trace_id", UUID.class)),
                        rows.getLong("request_version"),
                        rows.getTimestamp("last_requested_at").toInstant()));
    }

    @Override
    public void markProcessed(OperationWorkRequest request) {
        jdbc.update(
                """
                UPDATE tc.operation_work_request SET processed_version = :requestVersion
                WHERE trace_id = :traceId AND request_version = :requestVersion
                """,
                java.util.Map.of("traceId", request.traceId().toUuid(), "requestVersion", request.requestVersion()));
    }

    /** UNION убирает дубли spans и сохраняет important-only traces после ordinary/queue cleanup. */
    @Override
    public void requeueLiveTraces(Instant now) {
        jdbc.update("""
                INSERT INTO tc.operation_work_request
                    (trace_id, request_version, processed_version, last_requested_at)
                SELECT trace_id, 1, NULL, :now
                FROM (
                    SELECT trace_id FROM tc.span
                    UNION
                    SELECT trace_id FROM tc.important_trace WHERE expires_at > :now
                ) AS live
                ON CONFLICT (trace_id) DO UPDATE SET
                    request_version = operation_work_request.request_version + 1,
                    processed_version = NULL,
                    last_requested_at = EXCLUDED.last_requested_at
                """, java.util.Map.of("now", Timestamp.from(now)));
    }

    @Override
    public void deleteCompletedBefore(Instant cutoff) {
        jdbc.update("""
                DELETE FROM tc.operation_work_request
                WHERE processed_version = request_version AND last_requested_at < :cutoff
                """, java.util.Map.of("cutoff", Timestamp.from(cutoff)));
    }
}
