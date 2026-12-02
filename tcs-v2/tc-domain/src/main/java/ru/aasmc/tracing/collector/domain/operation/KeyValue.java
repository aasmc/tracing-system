package ru.aasmc.tracing.collector.domain.operation;

import java.util.Objects;

/**
 * Значение ключа корреляции в его канонической текстовой форме.
 *
 * @param key ключ корреляции
 * @param value значение
 */
public record KeyValue(String key, String value) {

    public KeyValue {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
    }
}
