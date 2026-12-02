package ru.aasmc.tracing.collector.domain.trace;

import java.util.Objects;

/**
 * Статус спана.
 *
 * @param code код статуса
 * @param message описание, обычно только для ошибок; {@code ""}, если его нет
 */
public record SpanStatus(StatusCode code, String message) {

    public static final SpanStatus UNSET = new SpanStatus(StatusCode.UNSET, "");

    public SpanStatus {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(message, "message");
    }

    public boolean isError() {
        return code == StatusCode.ERROR;
    }
}
