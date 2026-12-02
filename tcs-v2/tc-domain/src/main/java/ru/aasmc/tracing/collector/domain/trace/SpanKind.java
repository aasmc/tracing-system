package ru.aasmc.tracing.collector.domain.trace;

/** OpenTelemetry span kind with its OTLP numeric code, which is also the stored value. */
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

    /** The kind with {@code code}; a code this version does not know is {@link #UNSPECIFIED}. */
    public static SpanKind fromCode(int code) {
        for (SpanKind candidate : values()) {
            if (candidate.code == code) {
                return candidate;
            }
        }
        return UNSPECIFIED;
    }
}
