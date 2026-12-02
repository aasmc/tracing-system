package ru.aasmc.tracing.collector.domain.trace;

/** Код статуса спана OpenTelemetry с его числовым кодом OTLP, который также является хранимым значением. */
public enum StatusCode {
    UNSET(0),
    OK(1),
    ERROR(2);

    private final int code;

    StatusCode(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    /** Код статуса со значением {@code code}; неизвестный этой версии код даёт {@link #UNSET}. */
    public static StatusCode fromCode(int code) {
        for (StatusCode candidate : values()) {
            if (candidate.code == code) {
                return candidate;
            }
        }
        return UNSET;
    }
}
