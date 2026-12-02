package ru.aasmc.tracing.collector.domain.trace;

/** Вид спана OpenTelemetry с его числовым кодом OTLP, который также является хранимым значением. */
public enum SpanKind {
    UNSPECIFIED(0),
    INTERNAL(1),
    SERVER(2),
    CLIENT(3),
    PRODUCER(4),
    CONSUMER(5);

    private final int code;

    SpanKind(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    /** Вид с кодом {@code code}; неизвестный этой версии код даёт {@link #UNSPECIFIED}. */
    public static SpanKind fromCode(int code) {
        for (SpanKind candidate : values()) {
            if (candidate.code == code) {
                return candidate;
            }
        }
        return UNSPECIFIED;
    }
}
