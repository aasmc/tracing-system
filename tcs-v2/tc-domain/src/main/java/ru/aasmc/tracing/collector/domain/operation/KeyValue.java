package ru.aasmc.tracing.collector.domain.operation;

import java.util.Objects;

/**
 * A value of a correlation key, in its canonical text form.
 *
 * @param key the correlation key
 * @param value the value
 */
public record KeyValue(String key, String value) {

    public KeyValue {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
    }
}
