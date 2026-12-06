package ru.aasmc.tracing.collector.persistence;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * Keyset по {@code (started_at,id)} без OFFSET. Registry expiry проверяется напрямую, а не по потенциально
 * устаревшему {@code operation_trace.is_important}; поэтому expired important operation не возвращается даже до
 * следующего projector cleanup. Primary values и member IDs читаются массивами тем же оператором, без N+1 запросов.
 */
@Repository
public class JdbcImportantOperationRepository implements ImportantOperationRepository {

    static final String FIRST_PAGE = """
            SELECT i.id, i.definition_name, i.started_at, i.ended_at, i.has_errors, i.truncated,
                   ARRAY(SELECT value FROM tc.operation_instance values_source
                         CROSS JOIN LATERAL jsonb_array_elements_text(values_source.primary_values) AS values(value)
                         WHERE values_source.id = i.id ORDER BY value) AS primary_values,
                   ARRAY(SELECT member.trace_id FROM tc.operation_trace member
                         WHERE member.operation_id = i.id ORDER BY member.trace_id) AS member_ids
            FROM tc.operation_instance i
            WHERE i.started_at >= :from AND i.started_at < :to
              AND (CAST(:definition AS text) IS NULL OR i.definition_name = CAST(:definition AS text))
              AND (NOT :errorsOnly OR i.has_errors)
              AND EXISTS (
                  SELECT 1 FROM tc.operation_trace important_member
                  JOIN tc.important_trace t ON t.trace_id = important_member.trace_id
                  WHERE important_member.operation_id = i.id AND t.expires_at > :now)
            ORDER BY i.started_at, i.id
            LIMIT :limit
            """;

    static final String NEXT_PAGE = """
            SELECT i.id, i.definition_name, i.started_at, i.ended_at, i.has_errors, i.truncated,
                   ARRAY(SELECT value FROM tc.operation_instance values_source
                         CROSS JOIN LATERAL jsonb_array_elements_text(values_source.primary_values) AS values(value)
                         WHERE values_source.id = i.id ORDER BY value) AS primary_values,
                   ARRAY(SELECT member.trace_id FROM tc.operation_trace member
                         WHERE member.operation_id = i.id ORDER BY member.trace_id) AS member_ids
            FROM tc.operation_instance i
            WHERE i.started_at >= :from AND i.started_at < :to
              AND (CAST(:definition AS text) IS NULL OR i.definition_name = CAST(:definition AS text))
              AND (NOT :errorsOnly OR i.has_errors)
              AND EXISTS (
                  SELECT 1 FROM tc.operation_trace important_member
                  JOIN tc.important_trace t ON t.trace_id = important_member.trace_id
                  WHERE important_member.operation_id = i.id AND t.expires_at > :now)
              AND (i.started_at > :cursorStartedAt
                   OR (i.started_at = :cursorStartedAt AND i.id > :cursorId))
            ORDER BY i.started_at, i.id
            LIMIT :limit
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcImportantOperationRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<StoredOperation> search(ImportantOperationFilter filter, Instant now, int limit) {
        return jdbc.query(FIRST_PAGE, parameters(filter, now, limit), this::mapOperation);
    }

    @Override
    public List<StoredOperation> search(
            ImportantOperationFilter filter, Instant now, ImportantOperationPosition after, int limit) {
        MapSqlParameterSource parameters = parameters(filter, now, limit)
                .addValue("cursorStartedAt", Timestamp.from(after.startedAt()))
                .addValue("cursorId", after.operationId());
        return jdbc.query(NEXT_PAGE, parameters, this::mapOperation);
    }

    private StoredOperation mapOperation(ResultSet rows, int rowNum) throws SQLException {
        return new StoredOperation(
                rows.getObject("id", UUID.class),
                rows.getString("definition_name"),
                primaryValues(rows.getArray("primary_values")),
                rows.getTimestamp("started_at").toInstant(),
                rows.getTimestamp("ended_at").toInstant(),
                rows.getBoolean("has_errors"),
                rows.getBoolean("truncated"),
                memberIds(rows.getArray("member_ids")));
    }

    private static List<String> primaryValues(Array array) throws SQLException {
        try {
            return Arrays.stream((Object[]) array.getArray())
                    .map(String.class::cast)
                    .toList();
        } finally {
            array.free();
        }
    }

    private static Set<TraceId> memberIds(Array array) throws SQLException {
        try {
            return Arrays.stream((Object[]) array.getArray())
                    .map(UUID.class::cast)
                    .map(TraceId::fromUuid)
                    .collect(Collectors.toUnmodifiableSet());
        } finally {
            array.free();
        }
    }

    private static MapSqlParameterSource parameters(ImportantOperationFilter filter, Instant now, int limit) {
        return new MapSqlParameterSource()
                .addValue("from", Timestamp.from(filter.from()))
                .addValue("to", Timestamp.from(filter.to()))
                .addValue("now", Timestamp.from(now))
                .addValue("definition", filter.definitionName(), Types.VARCHAR)
                .addValue("errorsOnly", filter.errorsOnly())
                .addValue("limit", limit);
    }
}
