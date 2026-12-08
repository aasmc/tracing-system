package ru.aasmc.tracing.collector.ingest.partition;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.aasmc.tracing.collector.domain.retention.RetentionWindow;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;

/**
 * Обслуживание партиций и ресурсов по расписанию; расписание и запуск при старте подключает конфигурация
 * консьюмера, этот класс выполняет один цикл.
 *
 * <p>Цикл: создать партиции до {@code now + partitionsAhead}, удалить партиции, закончившиеся не позже границы
 * удаления, и — только после успешного удаления — удалить старые ресурсы и собрать статистику. Каждый шаг
 * выполняется в отдельной транзакции и берёт advisory-блокировку заново: шаги коммитятся по отдельности, потому
 * что удаление держит свои блокировки до коммита. Экземпляр, не получивший блокировку, пропускает шаг — цикл
 * выполняет тот, кто её взял.
 *
 * <p>Границы считаются по {@link RetentionWindow} от времени бина {@code Clock}. Сбой удаления по таймауту
 * блокировки ({@code 55P03}) пробрасывается вызывающему: удаление и очистка ресурсов при этом не происходят,
 * а следующий цикл пробует снова.
 *
 * <p>Gauge {@code tcs.partitions.ahead} — запас покрытия в секундах от текущего времени до
 * {@link PartitionRepository#coveredUntil()} с tag {@code backend=jdbc}; читается живьём при каждом опросе метрик,
 * поэтому остановившееся обслуживание видно как тающий запас. Счётчики {@code tcs.partitions.dropped{table=…}} растут по итогам
 * реально удалённых партиций — только после коммита шага удаления.
 */
public class PartitionMaintainer implements OrdinaryIndexMaintainer {

    private final PartitionRepository partitions;
    private final RetentionWindow window;
    private final Duration dropLockTimeout;
    private final Duration resourceRefreshInterval;
    private final Clock clock;
    private final PlatformTransactionManager transactionManager;
    private final MeterRegistry registry;
    private final Map<String, Counter> droppedByTable = new ConcurrentHashMap<>();

    public PartitionMaintainer(
            PartitionRepository partitions,
            RetentionWindow window,
            Duration dropLockTimeout,
            Duration resourceRefreshInterval,
            Clock clock,
            PlatformTransactionManager transactionManager,
            MeterRegistry registry) {
        this.partitions = partitions;
        this.window = window;
        this.dropLockTimeout = dropLockTimeout;
        this.resourceRefreshInterval = resourceRefreshInterval;
        this.clock = clock;
        this.transactionManager = transactionManager;
        this.registry = registry;
        // лямбда захватывает параметры, а не this: регистрация gauge в конструкторе не должна публиковать this
        Gauge.builder("tcs.partitions.ahead", () -> coveredAheadSeconds(partitions, clock))
                .tag("backend", "jdbc")
                .register(registry);
    }

    /**
     * Выполняет один цикл обслуживания.
     *
     * @return {@code true}, если этот экземпляр взял блокировку первого шага и цикл состоялся; шаги, чью
     *     блокировку в этот момент держал другой экземпляр, пропускаются, так что {@code true} не гарантирует,
     *     что выполнены все шаги. {@code false} — блокировку первого шага держал другой экземпляр, и цикл
     *     пропущен целиком
     * @throws org.springframework.dao.DataAccessException при сбое шага, например таймауте блокировки удаления
     *     (SQLSTATE {@code 55P03}); уже выполненные шаги остаются закоммиченными, невыполненные — нет
     */
    @Override
    public boolean runOnce() {
        Instant now = clock.instant();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        if (ensurePartitions(tx, now) == null) {
            return false;
        }
        Instant dropBoundary = window.dropBoundary(now);
        // подсчёт и удаление идут в одной транзакции под блокировкой: карта совпадает с фактически удалённым
        Map<String, Integer> dropped = underLock(tx, () -> {
            Map<String, Integer> byTable = partitions.countEndingBefore(dropBoundary);
            partitions.dropEndingBefore(dropBoundary, dropLockTimeout);
            return byTable;
        });
        if (dropped != null && !dropped.isEmpty()) {
            recordDropped(dropped);
            underLock(tx, () -> {
                partitions.deleteResourcesLastSeenBefore(dropBoundary.minus(resourceRefreshInterval));
                partitions.analyzeTables();
                return Boolean.TRUE;
            });
        }
        return true;
    }

    /**
     * Создаёт недостающие партиции немедленно, под той же advisory-блокировкой, что и цикл обслуживания.
     * Слушатель вызывает это при SQLSTATE {@code 23514} («нет партиции для строки») перед повтором пакета.
     *
     * @return {@code true}, если блокировка получена и ensure выполнен; {@code false}, если блокировку держал
     *     другой экземпляр — тогда создаёт партиции он
     */
    @Override
    public boolean ensureNow() {
        return ensurePartitions(new TransactionTemplate(transactionManager), clock.instant()) != null;
    }

    private Boolean ensurePartitions(TransactionTemplate tx, Instant now) {
        return underLock(tx, () -> {
            partitions.ensure(window.expiryBoundary(now), window.coverUntil(now), window.partitionWidth());
            return Boolean.TRUE;
        });
    }

    /** Выполняет шаг в отдельной транзакции под advisory-блокировкой; без блокировки шаг пропускается (null). */
    private <T> T underLock(TransactionTemplate tx, Supplier<T> step) {
        return tx.execute(status -> partitions.tryLock() ? step.get() : null);
    }

    /**
     * Запас покрытия в секундах: сколько приём проработает, если обслуживание остановится. Исчерпанное
     * покрытие прижимается к нулю — отрицательный запас не публикуется. При недоступной базе запас считается
     * исчерпанным — приём в этом состоянии всё равно стоит, а опрос метрик не должен падать вместе с базой.
     */
    private static double coveredAheadSeconds(PartitionRepository partitions, Clock clock) {
        try {
            return partitions
                    .coveredUntil()
                    .map(covered -> (double) Math.max(
                            0L, Duration.between(clock.instant(), covered).toSeconds()))
                    .orElse(0.0);
        } catch (DataAccessException exception) {
            return 0.0;
        }
    }

    private void recordDropped(Map<String, Integer> dropped) {
        dropped.forEach((table, count) -> droppedCounter(table).increment(count));
    }

    private Counter droppedCounter(String table) {
        return droppedByTable.computeIfAbsent(
                table,
                name -> Counter.builder("tcs.partitions.dropped")
                        .tag("table", name)
                        .register(registry));
    }
}
