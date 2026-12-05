package ru.aasmc.tracing.collector.query;

import java.util.Objects;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;

/** Точная пара индексируемого атрибута в настройке. */
public record AttributeCriterion(String key, String value) {

    public AttributeCriterion {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
    }

    KeyValue toDomain() {
        return new KeyValue(key, value);
    }

    static AttributeCriterion from(KeyValue criterion) {
        return new AttributeCriterion(criterion.key(), criterion.value());
    }
}
