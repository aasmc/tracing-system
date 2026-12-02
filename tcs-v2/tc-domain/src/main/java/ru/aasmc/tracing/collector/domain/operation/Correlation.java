package ru.aasmc.tracing.collector.domain.operation;

import java.time.Instant;
import java.util.Objects;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * Значение ключа корреляции на одном спане.
 *
 * @param traceId трейс спана
 * @param spanId спан, несущий значение
 * @param key ключ корреляции
 * @param value значение
 * @param spanStart когда спан начался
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
