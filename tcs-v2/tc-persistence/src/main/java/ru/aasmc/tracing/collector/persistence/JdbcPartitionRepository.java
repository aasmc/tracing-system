package ru.aasmc.tracing.collector.persistence;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * JDBC-адаптер {@link PartitionRepository}: тонкие вызовы {@code SECURITY DEFINER}-функций схемы {@code tc}.
 * Интервалы передаются фиксированным числом секунд, моменты времени — метками; каждая сессия пула работает в UTC.
 */
@Repository
public class JdbcPartitionRepository implements PartitionRepository {

    /** Произвольный, но фиксированный ключ advisory-блокировки обслуживания; у всех экземпляров он один и тот же. */
    private static final long LOCK_KEY = 0x7463_7061_7274_6974L;

    private static final String TRY_LOCK = "SELECT pg_try_advisory_xact_lock(:key)";
    private static final String ENSURE =
            "SELECT tc.ensure_partitions(:from, :until, make_interval(secs => :widthSeconds))";
    private static final String DROP =
            "SELECT tc.drop_partitions_ending_before(:bound, make_interval(secs => :lockTimeoutSeconds))";
    private static final String DELETE_RESOURCES = "SELECT tc.delete_resources_last_seen_before(:bound)";
    private static final String ANALYZE = "SELECT tc.analyze_data_tables()";

    /** Партиции, подлежащие удалению с той же границей, в разрезе родительских таблиц. */
    private static final String COUNT_ENDING_BEFORE =
            "SELECT parent_table, count(*) FROM tc.data_partition WHERE upper_bound <= :bound GROUP BY parent_table";

    /** Момент, до которого покрыты обе таблицы: меньший из максимумов по каждой родительской таблице. */
    private static final String COVERED_UNTIL =
            "SELECT min(u) FROM (SELECT max(upper_bound) AS u FROM tc.data_partition GROUP BY parent_table) s";

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcPartitionRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean tryLock() {
        return tryLock(LOCK_KEY);
    }

    @Override
    public boolean tryLock(long lockKey) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(
                    "tryLock must run inside a transaction: the advisory lock is transaction-scoped");
        }
        return Boolean.TRUE.equals(jdbc.queryForObject(TRY_LOCK, Map.of("key", lockKey), Boolean.class));
    }

    @Override
    public int ensure(Instant from, Instant until, Duration width) {
        return Objects.requireNonNull(
                jdbc.queryForObject(
                        ENSURE,
                        Map.of(
                                "from", Timestamp.from(from),
                                "until", Timestamp.from(until),
                                "widthSeconds", seconds(width)),
                        Integer.class),
                "ensure_partitions returned no row");
    }

    @Override
    public int dropEndingBefore(Instant bound, Duration lockTimeout) {
        return Objects.requireNonNull(
                jdbc.queryForObject(
                        DROP,
                        Map.of("bound", Timestamp.from(bound), "lockTimeoutSeconds", seconds(lockTimeout)),
                        Integer.class),
                "drop_partitions_ending_before returned no row");
    }

    @Override
    public Map<String, Integer> countEndingBefore(Instant bound) {
        return jdbc.query(COUNT_ENDING_BEFORE, Map.of("bound", Timestamp.from(bound)), resultSet -> {
            Map<String, Integer> counts = new LinkedHashMap<>();
            while (resultSet.next()) {
                counts.put(resultSet.getString(1), resultSet.getInt(2));
            }
            return counts;
        });
    }

    @Override
    public int deleteResourcesLastSeenBefore(Instant bound) {
        return Objects.requireNonNull(
                jdbc.queryForObject(DELETE_RESOURCES, Map.of("bound", Timestamp.from(bound)), Integer.class),
                "delete_resources_last_seen_before returned no row");
    }

    @Override
    public void analyzeTables() {
        jdbc.query(ANALYZE, Map.of(), resultSet -> {});
    }

    @Override
    public Optional<Instant> coveredUntil() {
        Timestamp covered = jdbc.queryForObject(COVERED_UNTIL, Map.of(), Timestamp.class);
        return Optional.ofNullable(covered).map(Timestamp::toInstant);
    }

    /** Точная конверсия в секунды: {@code toMillis()} потерял бы субмиллисекундную ширину партиции. */
    private static double seconds(Duration duration) {
        return duration.getSeconds() + duration.getNano() / 1_000_000_000.0;
    }
}
