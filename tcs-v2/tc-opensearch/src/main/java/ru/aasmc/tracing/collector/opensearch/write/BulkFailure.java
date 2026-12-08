package ru.aasmc.tracing.collector.opensearch.write;

/**
 * Ошибка обычной Bulk-записи с категорией, достаточной для retry и наблюдаемости. Сообщение содержит только
 * технические имена, HTTP status и тип серверной ошибки; документы, значения атрибутов и natural IDs в него не
 * попадают. Отсутствие concrete bucket отделено от mapping/content conflict, чтобы listener мог обеспечить buckets
 * только для expired/retry-сценария и не пересоздавал их при отравленном пакете.
 */
public final class BulkFailure extends RuntimeException {

    /** Категории сбоя без пользовательского payload. */
    public enum Category {
        /** Concrete index отсутствует: bucket мог истечь или ещё не быть обеспечен maintenance. */
        EXPIRED_BUCKET,
        /** Strict mapping, content или другой неисправимый повтором отказ документа. */
        NON_RETRIABLE,
        /** Тот же natural ID уже содержит другой content hash. */
        CONFLICT,
        /** Исчерпан ограниченный ретрай transport/429/503/timeout либо shard failure. */
        RETRY_EXHAUSTED,
        /** Ответ не позволяет доказать успех каждой операции. */
        INVALID_RESPONSE
    }

    private final Category category;
    private final boolean retriable;

    /**
     * Создаёт ошибку с безопасной диагностикой.
     *
     * @param category машинная категория сбоя
     * @param retriable можно ли повторить текущий sub-bulk внутри ограниченного backoff
     * @param message сообщение без payload и PII
     */
    public BulkFailure(Category category, boolean retriable, String message) {
        super(message);
        this.category = category;
        this.retriable = retriable;
    }

    /**
     * Создаёт ошибку с исходной transport/content причиной.
     *
     * @param category машинная категория сбоя
     * @param retriable можно ли повторить текущий sub-bulk
     * @param message сообщение без payload и PII
     * @param cause исходное исключение
     */
    public BulkFailure(Category category, boolean retriable, String message, Throwable cause) {
        super(message, cause);
        this.category = category;
        this.retriable = retriable;
    }

    /**
     * Возвращает категорию для метрик и обработки missing bucket.
     *
     * @return неизменяемая категория ошибки
     */
    public Category category() {
        return category;
    }

    /**
     * Показывает, разрешён ли внутренний повтор sub-bulk. После возврата этой ошибки вызывающий Kafka пакет
     * повторяется независимо от флага: флаг относится только к bounded backoff внутри executor.
     *
     * @return {@code true} только для временного отказа
     */
    public boolean retriable() {
        return retriable;
    }
}
