package ru.aasmc.tracing.collector.ingest.important;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.function.Supplier;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.aasmc.tracing.collector.persistence.ImportantTraceWriter;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;

/**
 * Обслуживание долговременного хранилища важных трейсов по расписанию: один чанк backfill новых правил и
 * пакетная очистка истёкших данных. Каждый шаг — отдельная транзакция под той же advisory-блокировкой, что и
 * обслуживание партиций, поэтому работу выполняет один экземпляр, а сбой шага откатывает только его пакет и
 * не задевает свежие строки: удаление идёт строго по {@code expires_at <= now} из часов приложения.
 *
 * <p>Очистка осиротевших ресурсов выполняется каждый цикл, а не только после удаления трейсов: сбой между
 * удалением реестра и очисткой ресурсов не оставляет мусор до следующего истечения. Метрики
 * {@code tcs.important.expired} и {@code tcs.important.backfill.traces} растут после коммита своего шага.
 */
public class ImportantTraceMaintenance {

    private final ImportantTraceWriter writer;
    private final ImportantBackfill backfill;
    private final PartitionRepository partitions;
    private final int cleanupBatchSize;
    private final Clock clock;
    private final PlatformTransactionManager transactionManager;
    private final Counter expiredTraces;
    private final Counter backfilledTraces;

    public ImportantTraceMaintenance(
            ImportantTraceWriter writer,
            ImportantBackfill backfill,
            PartitionRepository partitions,
            int cleanupBatchSize,
            Clock clock,
            PlatformTransactionManager transactionManager,
            MeterRegistry registry) {
        this.writer = writer;
        this.backfill = backfill;
        this.partitions = partitions;
        this.cleanupBatchSize = cleanupBatchSize;
        this.clock = clock;
        this.transactionManager = transactionManager;
        this.expiredTraces = Counter.builder("tcs.important.expired").register(registry);
        this.backfilledTraces = Counter.builder("tcs.important.backfill.traces").register(registry);
    }

    /**
     * Выполняет один цикл обслуживания.
     *
     * @return {@code true}, если блокировка первого шага получена и цикл состоялся; {@code false} — работу
     *     выполняет другой экземпляр
     */
    public boolean runOnce() {
        Instant now = clock.instant();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        Integer backfilled = underLock(tx, () -> backfill.runChunk(now));
        if (backfilled == null) {
            return false;
        }
        if (backfilled > 0) {
            backfilledTraces.increment(backfilled);
        }
        Integer expired = underLock(tx, () -> writer.deleteExpired(now, cleanupBatchSize));
        if (expired != null && expired > 0) {
            expiredTraces.increment(expired);
        }
        underLock(tx, () -> writer.deleteOrphanedResources(cleanupBatchSize));
        return true;
    }

    /** Выполняет шаг в отдельной транзакции под advisory-блокировкой; без блокировки шаг пропускается (null). */
    private <T> T underLock(TransactionTemplate tx, Supplier<T> step) {
        return tx.execute(status -> partitions.tryLock() ? step.get() : null);
    }
}
