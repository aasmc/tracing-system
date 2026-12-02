package ru.aasmc.tracing.collector.domain.trace;

import java.util.Objects;

/**
 * Status of a span.
 *
 * @param code the status code
 * @param message description, usually only for errors; {@code ""} when there is none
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
