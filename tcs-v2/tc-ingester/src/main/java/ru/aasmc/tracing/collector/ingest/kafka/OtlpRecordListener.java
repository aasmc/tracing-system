package ru.aasmc.tracing.collector.ingest.kafka;

import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.annotation.KafkaListener;
import ru.aasmc.tracing.collector.ingest.IngestMetrics;
import ru.aasmc.tracing.collector.ingest.IngestResult;
import ru.aasmc.tracing.collector.ingest.IngestService;
import ru.aasmc.tracing.collector.ingest.partition.PartitionMaintainer;

/**
 * Пакетный слушатель {@code otlp-traces}: делегирует пакет {@link IngestService} и фиксирует метрики.
 * Контейнер фиксирует смещения (AckMode.BATCH) только после возврата слушателя, то есть после коммита
 * транзакции базы: строки всегда записаны раньше смещений, а сбой между ними даёт идемпотентный повтор,
 * а не потерю.
 *
 * <p>Метрики пакета записываются после возврата транзакционного вызова — коммит к этому моменту состоялся,
 * поэтому упавшая и повторённая попытка не задваивает счётчики. Упавшая попытка не записывает ничего.
 *
 * <p>SQLSTATE {@code 23514} («нет партиции для строки») — единственный сбой, который слушатель обрабатывает
 * сам: недостающие партиции создаются ({@link PartitionMaintainer#ensureNow()}), а пакет повторяет обработчик
 * ошибок контейнера. Все прочие сбои уходят обработчику ошибок как есть.
 */
public class OtlpRecordListener {

    private final IngestService ingestService;
    private final PartitionMaintainer maintainer;
    private final IngestMetrics metrics;

    public OtlpRecordListener(IngestService ingestService, PartitionMaintainer maintainer, IngestMetrics metrics) {
        this.ingestService = ingestService;
        this.maintainer = maintainer;
        this.metrics = metrics;
    }

    /** Обрабатывает один пакет опроса; возврат означает, что транзакция базы закоммичена. */
    @KafkaListener(topics = "${tcs.ingest.topic}", containerFactory = IngesterKafkaConfiguration.OTLP_CONTAINER_FACTORY)
    public void onRecords(List<ConsumerRecord<String, byte[]>> records) {
        long started = System.nanoTime();
        try {
            IngestResult result = ingestService.ingest(records);
            metrics.batchCommitted(result, Duration.ofNanos(System.nanoTime() - started), records.size());
        } catch (DataIntegrityViolationException exception) {
            if (hasSqlState(exception, "23514")) {
                maintainer.ensureNow();
            }
            throw exception;
        }
    }

    private static boolean hasSqlState(Throwable throwable, String sqlState) {
        for (Throwable current = throwable; current != null; current = current.getCause()) {
            if (current instanceof SQLException sqlException && sqlState.equals(sqlException.getSQLState())) {
                return true;
            }
        }
        return false;
    }
}
