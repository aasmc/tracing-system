package ru.aasmc.tracing.collector.domain.attribute;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.Optional;
import java.util.SequencedMap;

/**
 * Атрибуты по ключам, в порядке производителя, который сохраняется для отображения. Неизменяемая копия без ключей
 * или значений {@code null}.
 *
 * @param values атрибуты
 */
public record Attributes(SequencedMap<String, AttributeValue> values) {

    private static final Attributes EMPTY = new Attributes(new LinkedHashMap<>());

    public Attributes {
        SequencedMap<String, AttributeValue> copy = new LinkedHashMap<>();
        values.forEach((key, value) -> copy.put(
                Objects.requireNonNull(key, "attribute key"), Objects.requireNonNull(value, "value of " + key)));
        values = Collections.unmodifiableSequencedMap(copy);
    }

    public static Attributes empty() {
        return EMPTY;
    }

    public Optional<AttributeValue> get(String key) {
        return Optional.ofNullable(values.get(key));
    }
}
