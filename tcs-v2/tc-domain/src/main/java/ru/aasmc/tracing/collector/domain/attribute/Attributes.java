package ru.aasmc.tracing.collector.domain.attribute;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.Optional;
import java.util.SequencedMap;

/**
 * Attributes by key, in the producer's order, which is kept for display. An immutable copy without {@code null} keys
 * or values.
 *
 * @param values the attributes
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
