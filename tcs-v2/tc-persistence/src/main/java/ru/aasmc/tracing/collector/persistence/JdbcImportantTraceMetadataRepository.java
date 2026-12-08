package ru.aasmc.tracing.collector.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * Читает registry отдельно от match-снимков и собирает их по trace ID. Обе выборки ограничены входным массивом;
 * срок проверяется в registry, поэтому истёкший трейс не маршрутизируется в important даже при оставшихся matches.
 */
@Repository("importantTraceMetadataRepository")
public class JdbcImportantTraceMetadataRepository implements ImportantTraceMetadataRepository {

    private static final String REGISTRY = """
            SELECT trace_id, expires_at FROM tc.important_trace
            WHERE trace_id = ANY (:traceIds::uuid[]) AND expires_at > :now
            ORDER BY trace_id
            """;
    private static final String MATCHES = """
            SELECT trace_id, rule_id, rule_name FROM tc.important_trace_rule_match
            WHERE trace_id = ANY (:traceIds::uuid[])
            ORDER BY trace_id, rule_id
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcImportantTraceMetadataRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<ImportantTraceMetadata> findUnexpired(TraceId traceId, Instant now) {
        return Optional.ofNullable(unexpired(List.of(traceId), now).get(traceId));
    }

    @Override
    public Map<TraceId, ImportantTraceMetadata> unexpired(Collection<TraceId> traceIds, Instant now) {
        if (traceIds.isEmpty()) {
            return Map.of();
        }
        UUID[] ids = traceIds.stream().map(TraceId::toUuid).distinct().toArray(UUID[]::new);
        MapSqlParameterSource parameters = new MapSqlParameterSource()
                .addValue("traceIds", JdbcArrays.of("uuid", ids))
                .addValue("now", Timestamp.from(now));
        Map<TraceId, Instant> expiries = new LinkedHashMap<>();
        jdbc.query(REGISTRY, parameters, (RowCallbackHandler) rows -> {
            expiries.put(
                    TraceId.fromUuid(rows.getObject("trace_id", UUID.class)),
                    rows.getTimestamp("expires_at").toInstant());
        });
        if (expiries.isEmpty()) {
            return Map.of();
        }
        Map<TraceId, List<ImportantTraceMetadata.MatchedRule>> matches = new HashMap<>();
        jdbc.query(MATCHES, parameters, (RowCallbackHandler) rows -> {
            TraceId traceId = TraceId.fromUuid(rows.getObject("trace_id", UUID.class));
            if (expiries.containsKey(traceId)) {
                matches.computeIfAbsent(traceId, ignored -> new java.util.ArrayList<>())
                        .add(new ImportantTraceMetadata.MatchedRule(
                                rows.getObject("rule_id", UUID.class), rows.getString("rule_name")));
            }
        });
        Map<TraceId, ImportantTraceMetadata> result = new LinkedHashMap<>();
        expiries.forEach((traceId, expiresAt) ->
                result.put(traceId, new ImportantTraceMetadata(expiresAt, matches.getOrDefault(traceId, List.of()))));
        return Map.copyOf(result);
    }
}
