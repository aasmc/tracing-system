package ru.aasmc.tracing.collector.domain.operation;

import java.time.Instant;
import java.util.Objects;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * A value of a correlation key on one span.
 *
 * @param traceId the trace of the span
 * @param spanId the span carrying the value
 * @param key the correlation key
 * @param value the value
 * @param spanStart when the span started
 */
public record Correlation(TraceId traceId, SpanId spanId, String key, String value, Instant spanStart) {

    public Correlation {
        Objects.requireNonNull(traceId, "traceId");
        Objects.requireNonNull(spanId, "spanId");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(spanStart, "spanStart");
    }

    public KeyValue keyValue() {
        return new KeyValue(key, value);
    }
}
