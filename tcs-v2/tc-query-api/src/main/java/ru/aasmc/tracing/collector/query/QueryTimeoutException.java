package ru.aasmc.tracing.collector.query;

import java.io.Serial;

/**
 * Запрос к базе не уложился в таймаут оператора ({@code tcs.query.statement-timeout}). Таймаут ограничивает
 * неселективные поиски: вызывающий сообщает клиенту о перегруженном запросе (обычно помогает второй критерий
 * или более узкий диапазон времени), а не повторяет его как есть.
 */
public final class QueryTimeoutException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    public QueryTimeoutException(String message, Throwable cause) {
        super(message, cause);
    }
}
