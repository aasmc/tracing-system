package ru.aasmc.tracing.collector.ingest.decode;

/**
 * Причина, по которой запись {@code otlp-traces} не принята в обработку. Попадает в заголовок
 * {@code tcs-dlq-reason} мёртвой очереди.
 */
public enum RejectionReason {

    /** Значение записи не разбирается как {@code ExportTraceServiceRequest} (битые байты, чужой формат). */
    UNDECODABLE,

    /** У спана неверный идентификатор: длина не 16/8 байт, все нули или родитель не 0/8 байт. */
    INVALID_ID,

    /** У спана конец раньше начала. */
    INVALID_TIME,

    /** Метка записи дальше в будущем, чем допускает настройка: часы продюсера сломаны. */
    FUTURE_TIMESTAMP
}
