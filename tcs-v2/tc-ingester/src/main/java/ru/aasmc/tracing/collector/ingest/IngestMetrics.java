package ru.aasmc.tracing.collector.ingest;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;

/**
 * Метрики приёма. Записывает их слушатель и только после возврата транзакционного
 * {@link IngestService#ingest}: к этому моменту коммит базы состоялся, поэтому сбой и повтор пакета не
 * задваивают счётчики. Счётчики, идущие внутри транзакции, при откате и повторе посчитали бы один логический
 * пакет дважды.
 *
 * <p>Семантика счётчиков — at-least-once обработка: они измеряют успешно закоммиченные попытки доставки, а
 * не уникальные вставленные строки. Повторная доставка после сброса консьюмер-группы — новая попытка и
 * считается снова (запись идемпотентна, метрики — нет); упавшая транзакционная попытка не считается вовсе.
 *
 * <p>Длительность и размер фиксируются только для успешно закоммиченных пакетов: таймер измеряет полезную
 * работу приёма, а не ожидание базы во время сбоев с повторами.
 */
public class IngestMetrics {

    private final Counter acceptedRecords;
    private final Counter expiredRecords;
    private final Counter deadLetteredRecords;
    private final Counter spansWritten;
    private final Counter attributesWritten;
    private final Counter keyMismatches;
    private final Counter tooLongValues;
    private final Counter importantTraces;
    private final Counter importantSpans;
    private final Timer batchDuration;
    private final DistributionSummary batchSize;

    public IngestMetrics(MeterRegistry registry) {
        this.acceptedRecords = recordsCounter(registry, "accepted");
        this.expiredRecords = recordsCounter(registry, "expired");
        this.deadLetteredRecords = recordsCounter(registry, "dead_letter");
        this.spansWritten = Counter.builder("tcs.ingest.spans").register(registry);
        this.attributesWritten = Counter.builder("tcs.ingest.attributes").register(registry);
        this.keyMismatches = Counter.builder("tcs.ingest.key.mismatch").register(registry);
        this.tooLongValues = Counter.builder("tcs.ingest.attributes.too.long").register(registry);
        this.importantTraces = Counter.builder("tcs.important.traces").register(registry);
        this.importantSpans = Counter.builder("tcs.important.spans").register(registry);
        this.batchDuration = Timer.builder("tcs.ingest.batch.duration").register(registry);
        this.batchSize = DistributionSummary.builder("tcs.ingest.batch.size").register(registry);
    }

    private static Counter recordsCounter(MeterRegistry registry, String outcome) {
        return Counter.builder("tcs.ingest.records").tag("outcome", outcome).register(registry);
    }

    /**
     * Фиксирует закоммиченный пакет: длительность обработки, размер и все бизнес-счётчики по итогу.
     *
     * @param result итог обработки, вернувшийся из транзакции после коммита
     * @param duration время обработки пакета слушателем
     * @param records прочитано записей в пакете опроса
     */
    public void batchCommitted(IngestResult result, Duration duration, int records) {
        batchDuration.record(duration);
        batchSize.record(records);
        acceptedRecords.increment(result.records() - result.expired() - result.deadLettered());
        expiredRecords.increment(result.expired());
        deadLetteredRecords.increment(result.deadLettered());
        spansWritten.increment(result.spans());
        attributesWritten.increment(result.attributeRows());
        keyMismatches.increment(result.keyMismatches());
        tooLongValues.increment(result.tooLongValues());
        importantTraces.increment(result.importantTraces());
        importantSpans.increment(result.importantSpans());
    }
}
