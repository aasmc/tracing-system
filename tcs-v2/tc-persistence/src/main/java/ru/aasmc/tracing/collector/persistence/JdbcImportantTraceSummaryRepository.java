package ru.aasmc.tracing.collector.persistence;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.domain.trace.TraceSummary;

/** Группирующий запрос сводок по полному набору important spans; ordinary таблицы не участвуют. */
@Repository("importantTraceSummaryRepository")
public class JdbcImportantTraceSummaryRepository implements TraceSummaryRepository {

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
            FROM tc.important_span
            WHERE trace_id = ANY (:traceIds)
            GROUP BY trace_id
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcImportantTraceSummaryRepository(NamedParameterJdbcTemplate jdbc) {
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
                JdbcTraceSummaryRepository.SUMMARY_ROW);
    }
}
