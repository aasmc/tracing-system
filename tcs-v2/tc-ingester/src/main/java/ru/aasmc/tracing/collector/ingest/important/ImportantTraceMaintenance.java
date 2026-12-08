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
 * пакетная очистка истёкших данных. Каждый шаг выполняется под собственной advisory-блокировкой
 * ({@link #LOCK_KEY}) текущего JDBC partition adapter, поэтому работу выполняет один экземпляр. OpenSearch
 * не откатывает частичный Bulk/delete: повтор опирается на deterministic IDs и DELETING fencing, а expired
 * registry выбирается строго по {@code expires_at <= now} из часов приложения.
 *
 * <p>Блокировка отделена от блокировки обслуживания партиций: долгий backfill важных трейсов удерживает
 * только свой ключ и не задерживает тики партиций, а два экземпляра этого обслуживания по-прежнему
 * сериализуются между собой.
 *
 * <p>Очистка осиротевших ресурсов выполняется каждый цикл, а не только после удаления трейсов: сбой между
 * удалением реестра и очисткой ресурсов не оставляет мусор до следующего истечения. Метрики
 * {@code tcs.important.expired} и {@code tcs.important.backfill.traces} растут после коммита своего шага.
 */
public class ImportantTraceMaintenance {

    /**
     * Собственный ключ advisory-блокировки обслуживания важных трейсов («tcimport»). Отличен от ключа
     * обслуживания партиций: долгий backfill не должен задерживать тики обслуживания партиций, а два
     * экземпляра important-обслуживания по-прежнему сериализуются между собой.
     */
    public static final long LOCK_KEY = 0x7463_696d_706f_7274L;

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

    /** Выполняет шаг в отдельной транзакции под собственной advisory-блокировкой; без блокировки шаг пропускается (null). */
    private <T> T underLock(TransactionTemplate tx, Supplier<T> step) {
        return tx.execute(status -> partitions.tryLock(LOCK_KEY) ? step.get() : null);
    }
}
