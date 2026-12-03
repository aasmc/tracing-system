package ru.aasmc.tracing.collector.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.testinfra.JdbcProbe;
import ru.aasmc.tracing.testinfra.LiquibaseMigrations;
import ru.aasmc.tracing.testinfra.TcContainers;
import ru.aasmc.tracing.testinfra.TestRoles;

/**
 * Каждый тест работает в своём дне (а для удаления — в своём месяце далёкого прошлого), чтобы партиции общей
 * схемы никогда не пересекались между тестами.
 */
@PersistenceIT
class PartitionRepositoryIT {

    private static final Duration WIDTH = Duration.ofMinutes(10);

    private final JdbcProbe probe = JdbcProbe.superuser();

    private final PartitionRepository partitions;
    private final PlatformTransactionManager transactionManager;

    PartitionRepositoryIT(PartitionRepository partitions, PlatformTransactionManager transactionManager) {
        this.partitions = partitions;
        this.transactionManager = transactionManager;
    }

    @BeforeEach
    void ingesterRole() {
        TestRoles.asIngester();
    }

    @AfterEach
    void clearRole() {
        TestRoles.clear();
    }

    private TestPartitions testPartitions() {
        return new TestPartitions(partitions);
    }

    @Test
    @DisplayName("ensure создаёт выровненные партиции обеих таблиц до границы, записывает их и идемпотентен")
    void given_noPartitions_when_ensure_then_bothTablesCoveredAndRecorded() {
        Instant day = Instant.parse("2031-03-01T00:00:00Z");
        int missing = missingPartitions(day, 4);

        int created = testPartitions().ensure(day.plusSeconds(180), day.plusSeconds(2100), WIDTH);
        int again = testPartitions().ensure(day.plusSeconds(180), day.plusSeconds(2100), WIDTH);

        assertThat(created).isEqualTo(missing);
        assertThat(again).isZero();
        for (String parent : List.of("span", "trace_attribute")) {
            List<JdbcProbe.Partition> ofDay = partitionsOf(parent, day);
            assertThat(ofDay)
                    .extracting(JdbcProbe.Partition::name)
                    .containsExactly(
                            parent + "_p20310301t000000000000",
                            parent + "_p20310301t001000000000",
                            parent + "_p20310301t002000000000",
                            parent + "_p20310301t003000000000");
            assertThat(ofDay.getFirst().lowerBound()).isEqualTo(day);
            assertThat(ofDay.getLast().upperBound()).isEqualTo(day.plus(Duration.ofMinutes(40)));
        }
    }

    @Test
    @DisplayName("ensure после смены ширины сохраняет покрытые диапазоны и продолжает без пересечений")
    void given_partitionsOfAnOlderWidth_when_ensureWithNewWidth_then_noOverlap() {
        Instant day = Instant.parse("2031-03-02T00:00:00Z");
        testPartitions().ensure(day, day.plus(Duration.ofMinutes(30)), WIDTH);

        testPartitions().ensure(day, day.plus(Duration.ofMinutes(60)), Duration.ofMinutes(15));

        List<JdbcProbe.Partition> ofDay = partitionsOf("span", day);
        assertThat(ofDay)
                .extracting(JdbcProbe.Partition::lowerBound)
                .containsExactly(
                        day,
                        day.plus(Duration.ofMinutes(10)),
                        day.plus(Duration.ofMinutes(20)),
                        day.plus(Duration.ofMinutes(30)),
                        day.plus(Duration.ofMinutes(45)));
        for (int i = 1; i < ofDay.size(); i++) {
            assertThat(ofDay.get(i).lowerBound())
                    .as(
                            "partition %s starts where the previous one ends",
                            ofDay.get(i).name())
                    .isEqualTo(ofDay.get(i - 1).upperBound());
        }
        assertThat(ofDay.getLast().upperBound()).isEqualTo(day.plus(Duration.ofMinutes(60)));
    }

    @Test
    @DisplayName("ensure пересоздаёт партицию, чья таблица удалена вручную")
    void given_partitionDroppedByHand_when_ensure_then_rangeCreatedAgain() {
        Instant day = Instant.parse("2031-03-03T00:00:00Z");
        testPartitions().ensure(day, day.plus(Duration.ofMinutes(20)), WIDTH);
        probe.update("DROP TABLE tc.span_p20310303t000000000000", Map.of());
        assertThat(probe.scalar(Boolean.class, "SELECT to_regclass('tc.span_p20310303t000000000000') IS NULL"))
                .isTrue();

        int created = testPartitions().ensure(day, day.plus(Duration.ofMinutes(20)), WIDTH);

        assertThat(created).isEqualTo(1);
        List<JdbcProbe.Partition> ofDay = partitionsOf("span", day);
        assertThat(ofDay)
                .extracting(JdbcProbe.Partition::name)
                .containsExactly("span_p20310303t000000000000", "span_p20310303t001000000000");
        assertThat(ofDay.getFirst().upperBound()).isEqualTo(day.plus(Duration.ofMinutes(10)));
    }

    @Test
    @DisplayName("ensure заполняет разрыв между партициями, не пересекая соседей")
    void given_gapBetweenPartitions_when_ensure_then_gapFilledWithoutOverlap() {
        Instant day = Instant.parse("2031-03-04T00:00:00Z");
        testPartitions().ensure(day, day.plus(Duration.ofMinutes(10)), WIDTH);
        testPartitions().ensure(day.plus(Duration.ofMinutes(30)), day.plus(Duration.ofMinutes(40)), WIDTH);

        int missing = missingPartitions(day, 4);
        int created = testPartitions().ensure(day, day.plus(Duration.ofMinutes(40)), WIDTH);

        assertThat(created).isEqualTo(missing);
        List<JdbcProbe.Partition> ofDay = partitionsOf("trace_attribute", day);
        assertThat(ofDay).hasSize(4);
        for (int i = 1; i < ofDay.size(); i++) {
            assertThat(ofDay.get(i).lowerBound()).isEqualTo(ofDay.get(i - 1).upperBound());
        }
    }

    @Test
    @DisplayName("ensure завершается, пока другая транзакция читает родителя и держит открытую вставку")
    void given_openReadAndInsertOnParent_when_ensure_then_completes() throws Exception {
        Instant day = Instant.parse("2031-03-05T00:00:00Z");
        testPartitions().ensure(day, day.plus(Duration.ofMinutes(10)), WIDTH);
        int missing = missingPartitions(day, 3);
        DataSource superuser = probe.dataSource();
        try (Connection connection = superuser.getConnection()) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.execute("SELECT count(*) FROM tc.span");
                statement.execute("INSERT INTO tc.span (received_at, start_time, span_id, duration_ns, resource_hash,"
                        + " trace_id, flags, kind, status_code, service_name, name, scope_name, attributes)"
                        + " VALUES ('2031-03-05 00:01:00+00', '2031-03-05 00:00:30+00', 1, 1000, 1,"
                        + " '11111111-1111-1111-1111-111111111111', 1, 2, 0, 'svc', 'op', '', '{}'::jsonb)");

                ExecutorService executor = Executors.newSingleThreadExecutor();
                try {
                    Future<Integer> future = executor.submit(() -> testPartitions()
                            .ensure(day.plus(Duration.ofMinutes(10)), day.plus(Duration.ofMinutes(30)), WIDTH));
                    assertThat(future.get(15, TimeUnit.SECONDS)).isEqualTo(missing);
                } finally {
                    executor.shutdownNow();
                }
            } finally {
                connection.rollback();
            }
        }
    }

    @Test
    @DisplayName("dropEndingBefore удаляет ровно партиции, заканчивающиеся не позже границы, и возвращает их число")
    void given_partitionsAroundTheBound_when_drop_then_onlyOlderDropped() {
        Instant month = Instant.parse("2020-01-01T00:00:00Z");
        testPartitions().ensure(month, month.plus(Duration.ofMinutes(30)), WIDTH);

        int dropped = partitions.dropEndingBefore(month.plus(Duration.ofMinutes(20)), Duration.ofSeconds(5));

        assertThat(dropped).isEqualTo(4);
        assertThat(partitionsOf("span", month))
                .extracting(JdbcProbe.Partition::name)
                .containsExactly("span_p20200101t002000000000");
        assertThat(partitionsOf("trace_attribute", month))
                .extracting(JdbcProbe.Partition::name)
                .containsExactly("trace_attribute_p20200101t002000000000");
    }

    @Test
    @DisplayName("countEndingBefore считает партиции под удаление в разрезе таблиц ровно так, как их удалит drop")
    void given_partitionsAroundTheBound_when_counted_then_matchesWhatDropRemoves() {
        Instant month = Instant.parse("2020-03-01T00:00:00Z");
        Instant bound = month.plus(Duration.ofMinutes(20));
        // в общей базе могут оставаться партиции других тестов с границей не позже bound — считаем дельту
        Map<String, Integer> beforeEnsure = partitions.countEndingBefore(bound);
        testPartitions().ensure(month, month.plus(Duration.ofMinutes(30)), WIDTH);

        Map<String, Integer> beforeDrop = partitions.countEndingBefore(bound);

        assertThat(beforeDrop.getOrDefault("span", 0) - beforeEnsure.getOrDefault("span", 0))
                .isEqualTo(2);
        assertThat(beforeDrop.getOrDefault("trace_attribute", 0) - beforeEnsure.getOrDefault("trace_attribute", 0))
                .isEqualTo(2);
        int dropped = partitions.dropEndingBefore(bound, Duration.ofSeconds(5));
        assertThat(dropped)
                .isEqualTo(
                        beforeDrop.values().stream().mapToInt(Integer::intValue).sum());
        assertThat(partitions.countEndingBefore(bound)).isEmpty();
    }

    @Test
    @DisplayName("dropEndingBefore сдаётся с 55P03 по таймауту блокировки, когда родитель заблокирован")
    void given_parentLocked_when_drop_then_lockTimeoutError() throws Exception {
        Instant month = Instant.parse("2020-02-01T00:00:00Z");
        testPartitions().ensure(month, month.plus(Duration.ofMinutes(20)), WIDTH);
        DataSource superuser = probe.dataSource();
        try (Connection connection = superuser.getConnection()) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.execute("LOCK TABLE tc.span IN ACCESS EXCLUSIVE MODE");

                long started = System.nanoTime();
                assertThatThrownBy(() ->
                                partitions.dropEndingBefore(month.plus(Duration.ofMinutes(20)), Duration.ofSeconds(1)))
                        .isInstanceOf(DataAccessException.class)
                        .rootCause()
                        .isInstanceOf(SQLException.class)
                        .satisfies(cause ->
                                assertThat(((SQLException) cause).getSQLState()).isEqualTo("55P03"));
                assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
            } finally {
                connection.rollback();
            }
        }

        int dropped = partitions.dropEndingBefore(month.plus(Duration.ofMinutes(20)), Duration.ofSeconds(5));
        assertThat(partitionsOf("span", month)).isEmpty();
        assertThat(dropped).isPositive();
    }

    @Test
    @DisplayName("субсекундные ширины партиций дают точные микросекундные границы и идемпотентный повтор")
    void given_subsecondWidths_when_ensure_then_exactBoundsAndIdempotent() {
        Instant halfSeconds = Instant.parse("2043-01-01T00:00:00Z");
        testPartitions().ensure(halfSeconds, halfSeconds.plusMillis(2000), Duration.ofMillis(500));

        List<JdbcProbe.Partition> parts = partitionsOf("span", halfSeconds);
        assertThat(parts)
                .extracting(JdbcProbe.Partition::lowerBound)
                .containsExactly(
                        halfSeconds,
                        halfSeconds.plusMillis(500),
                        halfSeconds.plusMillis(1000),
                        halfSeconds.plusMillis(1500));
        assertThat(parts)
                .extracting(JdbcProbe.Partition::name)
                .containsExactly(
                        "span_p20430101t000000000000",
                        "span_p20430101t000000500000",
                        "span_p20430101t000001000000",
                        "span_p20430101t000001500000");
        assertThat(testPartitions().ensure(halfSeconds, halfSeconds.plusMillis(2000), Duration.ofMillis(500)))
                .isZero();

        Instant micros = Instant.parse("2043-06-01T00:00:00Z");
        Duration width = Duration.ofNanos(1_500_000);
        testPartitions().ensure(micros, micros.plusNanos(6_000_000), width);

        List<JdbcProbe.Partition> microParts = partitionsOf("span", micros);
        assertThat(microParts)
                .extracting(JdbcProbe.Partition::lowerBound)
                .containsExactly(
                        micros, micros.plusNanos(1_500_000), micros.plusNanos(3_000_000), micros.plusNanos(4_500_000));
        assertThat(microParts.get(1).name()).isEqualTo("span_p20430601t000000001500");
        assertThat(testPartitions().ensure(micros, micros.plusNanos(6_000_000), width))
                .isZero();
    }

    @Test
    @DisplayName("два экземпляра берут блокировку обслуживания одновременно: получает ровно один")
    void given_oneInstanceHoldsTheLock_when_anotherTries_then_onlyTheHolderLocks() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean holderLocked = new AtomicBoolean();
        Thread holder = new Thread(() -> {
            TestRoles.asIngester();
            tx.executeWithoutResult(status -> {
                holderLocked.set(partitions.tryLock());
                held.countDown();
                try {
                    release.await(15, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        });
        holder.start();
        assertThat(held.await(15, TimeUnit.SECONDS)).isTrue();
        try {
            assertThat(holderLocked).isTrue();
            Boolean whileHeld = tx.execute(status -> partitions.tryLock());
            assertThat(whileHeld).isFalse();
        } finally {
            release.countDown();
        }
        holder.join(15_000);
        Boolean afterRelease = tx.execute(status -> partitions.tryLock());
        assertThat(afterRelease).isTrue();
    }

    @Test
    @DisplayName("deleteResourcesLastSeenBefore удаляет только ресурсы, виденные раньше границы")
    void given_oldAndNewResources_when_delete_then_onlyOldRemoved() {
        long oldHash = -20200101000001L;
        long newHash = -20200101000002L;
        probe.update("""
                INSERT INTO tc.resource (resource_hash, first_seen_at, last_seen_at, attributes)
                VALUES (:oldHash, '2020-03-01 00:00:00+00', '2020-03-01 00:00:00+00', '{}'::jsonb),
                       (:newHash, '2031-03-06 00:00:00+00', '2031-03-06 00:00:00+00', '{}'::jsonb)
                ON CONFLICT (resource_hash) DO NOTHING
                """, Map.of("oldHash", oldHash, "newHash", newHash));

        int deleted = partitions.deleteResourcesLastSeenBefore(Instant.parse("2020-06-01T00:00:00Z"));

        assertThat(deleted).isEqualTo(1);
        assertThat(probe.resource(oldHash)).isNull();
        assertThat(probe.resource(newHash)).isNotNull();
    }

    @Test
    @DisplayName("analyzeTables под ролью ingester'а оставляет статистику планировщика для родителей и каждой партиции")
    void given_partitionsWithRows_when_analyzeAsIngester_then_statisticsExist() throws Exception {
        Instant day = Instant.parse("2031-03-06T00:00:00Z");
        testPartitions().ensure(day, day.plus(Duration.ofMinutes(10)), WIDTH);
        probe.update("""
                INSERT INTO tc.span (received_at, start_time, span_id, duration_ns, resource_hash,
                                     trace_id, flags, kind, status_code, service_name, name, scope_name, attributes)
                VALUES ('2031-03-06 00:01:00+00', '2031-03-06 00:00:30+00', 2, 1000, 2,
                        '22222222-2222-2222-2222-222222222222', 1, 2, 0, 'svc', 'op', '', '{}'::jsonb)
                ON CONFLICT DO NOTHING
                """, Map.of());
        probe.update("""
                INSERT INTO tc.trace_attribute (received_at, start_time, span_id, trace_id, key, value)
                VALUES ('2031-03-06 00:01:00+00', '2031-03-06 00:00:30+00', 2,
                        '22222222-2222-2222-2222-222222222222', 'analyze.key', 'v')
                ON CONFLICT DO NOTHING
                """, Map.of());

        partitions.analyzeTables();
        try (Connection ingester = DriverManager.getConnection(
                        TcContainers.postgres().getJdbcUrl(),
                        "tc_ingester",
                        LiquibaseMigrations.passwordOf("tc_ingester"));
                Statement statement = ingester.createStatement()) {
            statement.execute("SELECT tc.analyze_data_tables()");
        }

        assertThat(probe.scalar(
                        Long.class,
                        "SELECT count(*) FROM pg_stats WHERE schemaname = 'tc' AND tablename IN"
                                + " ('span', 'trace_attribute')"))
                .isPositive();
        assertThat(
                        probe.scalar(
                                Long.class,
                                "SELECT count(*) FROM pg_stats WHERE schemaname = 'tc' AND tablename = 'span_p20310306t000000000000'"))
                .isPositive();
        for (String partition :
                new String[] {"span_p20310306t000000000000", "trace_attribute_p20310306t000000000000"}) {
            assertThat(probe.scalar(
                            Long.class,
                            "SELECT count(*) FROM pg_stats WHERE schemaname = 'tc' AND tablename = :tablename",
                            Map.of("tablename", partition)))
                    .as("statistics for %s", partition)
                    .isPositive();
        }
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT count(*) FROM pg_stat_user_tables t"
                                + " WHERE t.schemaname = 'tc' AND t.n_live_tup > 0"
                                + " AND (t.relname LIKE 'span\\_p%' OR t.relname LIKE 'trace\\_attribute\\_p%')"
                                + " AND NOT EXISTS (SELECT 1 FROM pg_stats s"
                                + " WHERE s.schemaname = 'tc' AND s.tablename = t.relname)"))
                .as("every partition with rows has statistics")
                .isZero();
    }

    @Test
    @DisplayName("tryLock вне транзакции падает сразу вместо немедленного освобождения блокировки")
    void given_noTransaction_when_tryLock_then_illegalState() {
        assertThatThrownBy(() -> partitions.tryLock())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("transaction");
    }

    @Test
    @DisplayName("coveredUntil — момент, до которого у обоих родителей есть партиции")
    void given_partitions_when_coveredUntil_then_smallerOfThePerParentMaxima() {
        Instant day = Instant.parse("2031-03-07T00:00:00Z");
        testPartitions().ensure(day, day.plus(Duration.ofMinutes(20)), WIDTH);

        Instant spanMax = probe.partitions("span").stream()
                .map(JdbcProbe.Partition::upperBound)
                .max(Comparator.naturalOrder())
                .orElseThrow();
        Instant attributeMax = probe.partitions("trace_attribute").stream()
                .map(JdbcProbe.Partition::upperBound)
                .max(Comparator.naturalOrder())
                .orElseThrow();

        assertThat(partitions.coveredUntil()).contains(spanMax.isBefore(attributeMax) ? spanMax : attributeMax);
    }

    /** Сколько партиций из первых {@code perParent} диапазонов дня ещё не создано, по обеим таблицам. */
    private int missingPartitions(Instant day, int perParent) {
        return 2 * perParent
                - partitionsOf("span", day).size()
                - partitionsOf("trace_attribute", day).size();
    }

    private List<JdbcProbe.Partition> partitionsOf(String parent, Instant day) {
        return probe.partitions(parent).stream()
                .filter(partition -> !partition.lowerBound().isBefore(day)
                        && partition.lowerBound().isBefore(day.plus(Duration.ofDays(1))))
                .toList();
    }
}
