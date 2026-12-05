package ru.aasmc.tracing.collector.query;

import java.io.Serial;

/**
 * Нарушение правил прикладного API: недопустимые параметры поиска или настроек либо запрошенный объект, которого
 * нет. Несёт стабильный {@link QueryErrorCode}, по которому REST-слой строит ответ с ошибкой.
 */
public final class QueryViolationException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final QueryErrorCode code;

    public QueryViolationException(QueryErrorCode code, String message) {
        super(code + ": " + message);
        this.code = code;
    }

    public QueryViolationException(QueryErrorCode code, String message, Throwable cause) {
        super(code + ": " + message, cause);
        this.code = code;
    }

    public QueryErrorCode code() {
        return code;
    }
}
