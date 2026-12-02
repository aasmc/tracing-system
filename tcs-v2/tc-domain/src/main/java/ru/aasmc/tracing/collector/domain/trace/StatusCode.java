package ru.aasmc.tracing.collector.domain.trace;

/** OpenTelemetry span status code with its OTLP numeric code, which is also the stored value. */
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

    /** The status code with {@code code}; a code this version does not know is {@link #UNSET}. */
    public static StatusCode fromCode(int code) {
        for (StatusCode candidate : values()) {
            if (candidate.code == code) {
                return candidate;
            }
        }
        return UNSET;
    }
}
