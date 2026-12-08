package ru.aasmc.tracing.collector.ingest.kafka;

import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.annotation.KafkaListener;
import ru.aasmc.tracing.collector.ingest.IngestMetrics;
import ru.aasmc.tracing.collector.ingest.IngestResult;
import ru.aasmc.tracing.collector.ingest.IngestService;
import ru.aasmc.tracing.collector.ingest.partition.OrdinaryIndexMaintainer;
import ru.aasmc.tracing.collector.opensearch.write.BulkFailure;

/**
 * Пакетный слушатель {@code otlp-traces}: делегирует пакет {@link IngestService} и фиксирует метрики.
 * Контейнер фиксирует смещения (AckMode.BATCH) только после полного ordinary/work/important возврата: документы
 * записаны раньше смещений, а сбой между ними даёт идемпотентный повтор, а не потерю. Исключение независимо от
 * результата предыдущих sub-bulk не подтверждает offsets.
 *
 * <p>Метрики пакета записываются только после успешного возврата, поэтому упавшая и повторённая попытка не
 * задваивает счётчики неуспешной обработки.
 *
 * <p>SQLSTATE {@code 23514} и OpenSearch expired bucket обрабатываются одинаково: listener вызывает
 * {@link OrdinaryIndexMaintainer#ensureNow()}, не пересоздаёт expired диапазон и передаёт пакет обработчику
 * ошибок контейнера. Все прочие сбои уходят ему без дополнительных действий.
 */
public class OtlpRecordListener {

    private static final Logger LOGGER = LoggerFactory.getLogger(OtlpRecordListener.class);

    private final IngestService ingestService;
    private final OrdinaryIndexMaintainer maintainer;
    private final IngestMetrics metrics;

    public OtlpRecordListener(IngestService ingestService, OrdinaryIndexMaintainer maintainer, IngestMetrics metrics) {
        this.ingestService = ingestService;
        this.maintainer = maintainer;
        this.metrics = metrics;
    }

    /** Обрабатывает один пакет опроса; возврат разрешает BATCH commit, исключение оставляет offsets незафиксированными. */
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
        } catch (BulkFailure failure) {
            if (failure.category() == BulkFailure.Category.EXPIRED_BUCKET) {
                maintainer.ensureNow();
            }
            throw failure;
        } catch (RuntimeException | Error exception) {
            // Сохраняем исходный failure перед retry: offsets по-прежнему не подтверждаются.
            LOGGER.error("OTLP batch failed before Kafka acknowledgement", exception);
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
