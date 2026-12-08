package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.aasmc.tracing.collector.ingest.partition.PartitionMaintainer;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.testinfra.JdbcProbe;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TestRoles;

/**
 * Цикл обслуживания партиций под управлением тестовых часов. Каждый тест работает в своём месяце 2041 года,
 * чтобы границы удаления одного теста не задевали партиции другого.
 */
@IngesterIT
@TestPropertySource(properties = "tc.test.jdbc-writer=true")
class PartitionMaintainerIT {

    private static final Duration WIDTH = Duration.ofMinutes(10);
    private static final Instant NOW_ENSURE = Instant.parse("2041-03-01T12:00:00Z");
    private static final Instant NOW_LOCKED = Instant.parse("2041-06-01T12:00:00Z");
    private static final Instant NOW_TIMEOUT = Instant.parse("2041-09-01T12:00:00Z");

    private final JdbcProbe probe = JdbcProbe.superuser();

    private final PartitionMaintainer maintainer;
    private final PartitionRepository partitions;
    private final MutableClock clock;
    private final TransactionTemplate tx;
    private final MeterRegistry registry;

    PartitionMaintainerIT(
            PartitionMaintainer maintainer,
            PartitionRepository partitions,
            MutableClock clock,
            PlatformTransactionManager transactionManager,
            MeterRegistry registry) {
        this.maintainer = maintainer;
        this.partitions = partitions;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
        this.registry = registry;
    }

    @BeforeEach
    void ingesterRole() {
        TestRoles.asIngester();
    }

    @AfterEach
    void clearRoleAndClock() {
        TestRoles.clear();
        clock.reset();
    }

    @Test
    @DisplayName("один цикл создаёт партиции вперёд по часам, удаляет просроченные и чистит старые ресурсы")
    void given_clockAndOldState_when_runOnce_then_ensuredDroppedAndCleaned() {
        clock.setInstant(NOW_ENSURE);
        Instant old = NOW_ENSURE.minus(Duration.ofHours(2));
        new TestPartitions(partitions).ensure(old, old.plus(Duration.ofMinutes(30)), WIDTH);
        probe.update("""
                INSERT INTO tc.resource (resource_hash, first_seen_at, last_seen_at, attributes)
                VALUES (4190000001, '2041-01-01 00:00:00+00', '2041-01-01 00:00:00+00', '{}'::jsonb)
                ON CONFLICT (resource_hash) DO NOTHING
                """, Map.of());

        boolean performed = maintainer.runOnce();

        assertThat(performed).isTrue();
        assertThat(probe.partitions("span"))
                .anyMatch(partition -> !partition.lowerBound().isAfter(NOW_ENSURE)
                        && partition.upperBound().isAfter(NOW_ENSURE));
        assertThat(probe.partitions("trace_attribute"))
                .anyMatch(partition -> !partition.lowerBound().isAfter(NOW_ENSURE)
                        && partition.upperBound().isAfter(NOW_ENSURE));
        assertThat(probe.partitions("span").stream()
                        .map(JdbcProbe.Partition::upperBound)
                        .max(Instant::compareTo)
                        .orElseThrow())
                .isAfterOrEqualTo(NOW_ENSURE.plus(Duration.ofMinutes(30)));
        assertThat(probe.partitions("span"))
                .noneMatch(partition -> !partition.upperBound().isAfter(NOW_ENSURE.minus(Duration.ofHours(1))));
        assertThat(probe.resource(4190000001L)).isNull();

        // повторный цикл: удалять нечего, очистка ресурсов пропускается, цикл всё равно выполнен
        assertThat(maintainer.runOnce()).isTrue();
    }

    @Test
    @DisplayName("когда блокировку держит другой экземпляр, цикл пропускается и ничего не создаётся")
    void given_lockHeldElsewhere_when_runOnce_then_skipped() throws Exception {
        clock.setInstant(NOW_LOCKED);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = new Thread(() -> {
            TestRoles.asIngester();
            tx.executeWithoutResult(status -> {
                partitions.tryLock();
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
            assertThat(maintainer.runOnce()).isFalse();
        } finally {
            release.countDown();
        }
        holder.join(15_000);

        assertThat(probe.partitions("span"))
                .noneMatch(partition -> !partition.lowerBound().isAfter(NOW_LOCKED)
                        && partition.upperBound().isAfter(NOW_LOCKED));
    }

    @Test
    @DisplayName("удаление, не получившее блокировку вовремя, падает и оставляет просроченные партиции на месте")
    void given_parentLocked_when_runOnce_then_dropFailsAndStateUnchanged() throws Exception {
        clock.setInstant(NOW_TIMEOUT);
        Instant old = NOW_TIMEOUT.minus(Duration.ofHours(2));
        // покрыт диапазон и вперёд: шаг ensure тогда не берёт блокировок родителя, и цикл доходит до удаления
        new TestPartitions(partitions).ensure(old, NOW_TIMEOUT.plus(Duration.ofHours(1)), WIDTH);
        double spanDroppedBefore = droppedCount("span");
        double attributeDroppedBefore = droppedCount("trace_attribute");
        DataSource superuser = probe.dataSource();
        try (Connection connection = superuser.getConnection()) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.execute("LOCK TABLE tc.span IN ACCESS EXCLUSIVE MODE");

                assertThatThrownBy(maintainer::runOnce).isInstanceOf(DataAccessException.class);
            } finally {
                connection.rollback();
            }
        }

        assertThat(probe.partitions("span"))
                .anyMatch(partition -> partition.upperBound().isAfter(old)
                        && !partition.upperBound().isAfter(NOW_TIMEOUT.minus(Duration.ofHours(1))));
        // откаченное удаление не считается: счётчики удалённых партиций не выросли
        assertThat(droppedCount("span")).isEqualTo(spanDroppedBefore);
        assertThat(droppedCount("trace_attribute")).isEqualTo(attributeDroppedBefore);
    }

    @Test
    @DisplayName("gauge запаса партиций: покрытие в будущем даёт секунды от часов до coveredUntil")
    void given_coverageAhead_when_gaugeRead_then_secondsBeyondNow() {
        clock.setInstant(NOW_ENSURE);
        maintainer.runOnce();

        double expected = Duration.between(NOW_ENSURE, partitions.coveredUntil().orElseThrow())
                .toSeconds();
        assertThat(gaugeValue()).isEqualTo(expected).isPositive();
    }

    @Test
    @DisplayName("gauge запаса партиций: исчерпанное покрытие прижимается к нулю, а не уходит в минус")
    void given_exhaustedCoverage_when_gaugeRead_then_zero() {
        Instant covered = partitions.coveredUntil().orElseThrow();
        // часы за пределами любого покрытия: запас отрицательный, но публикуется ноль
        clock.setInstant(covered.plus(Duration.ofDays(1)));

        assertThat(gaugeValue()).isZero();
    }

    @Test
    @DisplayName("gauge запаса партиций: без партиций запас нулевой, покрытие восстанавливается обслуживанием")
    void given_noPartitions_when_gaugeRead_then_zero() {
        for (String parent : List.of("span", "trace_attribute")) {
            probe.partitions(parent)
                    .forEach(partition -> probe.update("DROP TABLE IF EXISTS tc." + partition.name(), Map.of()));
        }
        probe.update("DELETE FROM tc.data_partition", Map.of());
        try {
            assertThat(gaugeValue()).isZero();
        } finally {
            // общая база: покрытие вокруг реального «сейчас» восстанавливается тем же обслуживанием
            clock.reset();
            maintainer.runOnce();
        }
    }

    private double gaugeValue() {
        return registry.get("tcs.partitions.ahead")
                .tag("backend", "jdbc")
                .gauge()
                .value();
    }

    private double droppedCount(String table) {
        Counter counter =
                registry.find("tcs.partitions.dropped").tag("table", table).counter();
        return counter == null ? 0.0 : counter.count();
    }
}
