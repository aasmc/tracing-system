package ru.aasmc.tracing.collector.ingest.important;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Supplier;
import ru.aasmc.tracing.collector.opensearch.operation.OpenSearchLeaseRepository;
import ru.aasmc.tracing.collector.opensearch.operation.OpenSearchLeaseRepository.Lease;
import ru.aasmc.tracing.collector.persistence.ImportantTraceWriter;

/**
 * Обслуживание долговременного хранилища важных трейсов: один чанк backfill новых правил и пакетная очистка
 * истёкших данных. Работу сериализует общий OpenSearch lease с монотонным fencing token. Перед каждым шагом
 * проверяются owner, token и expiry; release сохраняет историю token для следующего владельца. OpenSearch не
 * откатывает частичный Bulk/delete: повтор опирается на deterministic IDs и DELETING fencing, а expired registry
 * выбирается строго по {@code expires_at <= now} из часов приложения.
 *
 * <p>Lease важных трейсов отделён от ordinary retention, поэтому долгий backfill не задерживает ordinary ticks.
 * Очистка осиротевших ресурсов выполняется каждый цикл: сбой между удалением реестра и очисткой ресурсов не
 * оставляет мусор до следующего истечения.
 */
public class ImportantTraceMaintenance {

    public static final String LEASE_NAME = "important-maintenance";

    private final ImportantTraceWriter writer;
    private final ImportantBackfill backfill;
    private final OpenSearchLeaseRepository leases;
    private final int cleanupBatchSize;
    private final Clock clock;
    private final Counter expiredTraces;
    private final Counter backfilledTraces;
    private final String owner;
    private final Duration leaseDuration;

    public ImportantTraceMaintenance(
            ImportantTraceWriter writer,
            ImportantBackfill backfill,
            OpenSearchLeaseRepository leases,
            int cleanupBatchSize,
            Clock clock,
            MeterRegistry registry,
            String owner,
            Duration leaseDuration) {
        if (owner == null || owner.isBlank()) {
            throw new IllegalArgumentException("OpenSearch important lease owner must not be blank");
        }
        if (leaseDuration == null || leaseDuration.isZero() || leaseDuration.isNegative()) {
            throw new IllegalArgumentException("OpenSearch important lease duration must be positive");
        }
        this.writer = writer;
        this.backfill = backfill;
        this.leases = leases;
        this.cleanupBatchSize = cleanupBatchSize;
        this.clock = clock;
        this.owner = owner;
        this.leaseDuration = leaseDuration;
        this.expiredTraces = Counter.builder("tcs.important.expired").register(registry);
        this.backfilledTraces = Counter.builder("tcs.important.backfill.traces").register(registry);
    }

    /**
     * Выполняет один цикл обслуживания.
     *
     * @return {@code true}, если lease получен и цикл состоялся; {@code false} — работу выполняет другой экземпляр
     */
    public boolean runOnce() {
        Optional<Lease> acquired = leases.acquire(LEASE_NAME, owner, clock.instant(), leaseDuration);
        if (acquired.isEmpty()) {
            return false;
        }
        Lease lease = acquired.orElseThrow();
        try {
            int backfilled = underLease(lease, () -> backfill.runChunk(clock.instant()));
            if (backfilled > 0) {
                backfilledTraces.increment(backfilled);
            }
            int expired = underLease(lease, () -> writer.deleteExpired(clock.instant(), cleanupBatchSize));
            if (expired > 0) {
                expiredTraces.increment(expired);
            }
            underLease(lease, () -> writer.deleteOrphanedResources(cleanupBatchSize));
            return true;
        } finally {
            leases.release(lease, clock.instant());
        }
    }

    private <T> T underLease(Lease lease, Supplier<T> step) {
        leases.validate(lease, clock.instant());
        return step.get();
    }
}
