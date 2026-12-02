package ru.aasmc.tracing.collector.ingest.partition;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;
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
 */
public class PartitionMaintainer {

    private final PartitionRepository partitions;
    private final RetentionWindow window;
    private final Duration dropLockTimeout;
    private final Duration resourceRefreshInterval;
    private final Clock clock;
    private final PlatformTransactionManager transactionManager;

    public PartitionMaintainer(
            PartitionRepository partitions,
            RetentionWindow window,
            Duration dropLockTimeout,
            Duration resourceRefreshInterval,
            Clock clock,
            PlatformTransactionManager transactionManager) {
        this.partitions = partitions;
        this.window = window;
        this.dropLockTimeout = dropLockTimeout;
        this.resourceRefreshInterval = resourceRefreshInterval;
        this.clock = clock;
        this.transactionManager = transactionManager;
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
    public boolean runOnce() {
        Instant now = clock.instant();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        Boolean ensured = underLock(tx, () -> {
            partitions.ensure(window.expiryBoundary(now), window.coverUntil(now), window.partitionWidth());
            return Boolean.TRUE;
        });
        if (ensured == null) {
            return false;
        }
        Integer dropped = underLock(tx, () -> partitions.dropEndingBefore(window.dropBoundary(now), dropLockTimeout));
        if (dropped != null && dropped > 0) {
            underLock(tx, () -> {
                partitions.deleteResourcesLastSeenBefore(
                        window.dropBoundary(now).minus(resourceRefreshInterval));
                partitions.analyzeTables();
                return Boolean.TRUE;
            });
        }
        return true;
    }

    /** Выполняет шаг в отдельной транзакции под advisory-блокировкой; без блокировки шаг пропускается (null). */
    private <T> T underLock(TransactionTemplate tx, Supplier<T> step) {
        return tx.execute(status -> partitions.tryLock() ? step.get() : null);
    }
}
