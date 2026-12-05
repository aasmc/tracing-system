package ru.aasmc.tracing.collector.ingest;

import java.util.Objects;
import ru.aasmc.tracing.collector.persistence.IngestBatch;

/**
 * Итог обработки одного пакета опроса Kafka — вход метрик приёма. Возвращается через прокси транзакции
 * слушателю, который и записывает счётчики: к этому моменту коммит состоялся, поэтому повтор пакета после
 * сбоя не задваивает метрики.
 *
 * @param records прочитано записей
 * @param spans записано спанов (после дедупликации пакета)
 * @param attributeRows записано строк индекса атрибутов
 * @param expired пропущено просроченных записей (включая записи без метки времени)
 * @param deadLettered отправлено в мёртвую очередь
 * @param keyMismatches принято записей, чей ключ не совпал ни с одним идентификатором трейса полезной нагрузки
 * @param tooLongValues поисковых значений, не попавших в индекс из-за превышения предела длины
 * @param importantTraces трейсов классифицировано и скопировано в долговременное хранилище
 * @param importantSpans строк спанов вставлено в долговременное хранилище
 */
public record IngestResult(
        int records,
        int spans,
        int attributeRows,
        int expired,
        int deadLettered,
        int keyMismatches,
        int tooLongValues,
        int importantTraces,
        int importantSpans) {

    public IngestResult {
        if (records < 0
                || spans < 0
                || attributeRows < 0
                || expired < 0
                || deadLettered < 0
                || keyMismatches < 0
                || tooLongValues < 0
                || importantTraces < 0
                || importantSpans < 0) {
            throw new IllegalArgumentException("counts must not be negative");
        }
    }

    /** Итог по прочитанным записям, построенному пакету и счётчикам пропущенных и отклонённых записей. */
    public static IngestResult of(
            int records,
            IngestBatch batch,
            int expired,
            int deadLettered,
            int keyMismatches,
            int tooLongValues,
            int importantTraces,
            int importantSpans) {
        Objects.requireNonNull(batch, "batch");
        return new IngestResult(
                records,
                batch.spans().size(),
                batch.attributes().size(),
                expired,
                deadLettered,
                keyMismatches,
                tooLongValues,
                importantTraces,
                importantSpans);
    }
}
