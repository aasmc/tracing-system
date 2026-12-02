package ru.aasmc.tracing.collector.ingest;

import java.util.Objects;
import ru.aasmc.tracing.collector.persistence.IngestBatch;

/**
 * Итог обработки одного пакета опроса Kafka — вход метрик приёма.
 *
 * @param records прочитано записей
 * @param spans записано спанов (после дедупликации пакета)
 * @param attributeRows записано строк индекса атрибутов
 * @param expired пропущено просроченных записей (включая записи без метки времени)
 * @param deadLettered отправлено в мёртвую очередь
 */
public record IngestResult(int records, int spans, int attributeRows, int expired, int deadLettered) {

    public IngestResult {
        if (records < 0 || spans < 0 || attributeRows < 0 || expired < 0 || deadLettered < 0) {
            throw new IllegalArgumentException("counts must not be negative");
        }
    }

    /** Итог по прочитанным записям, построенному пакету и счётчикам пропущенных и отклонённых записей. */
    public static IngestResult of(int records, IngestBatch batch, int expired, int deadLettered) {
        Objects.requireNonNull(batch, "batch");
        return new IngestResult(
                records, batch.spans().size(), batch.attributes().size(), expired, deadLettered);
    }
}
