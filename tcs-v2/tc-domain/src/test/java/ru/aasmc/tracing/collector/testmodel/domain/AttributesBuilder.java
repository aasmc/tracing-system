package ru.aasmc.tracing.collector.testmodel.domain;

import java.util.LinkedHashMap;
import java.util.SequencedMap;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue;
import ru.aasmc.tracing.collector.domain.attribute.Attributes;

/** Собирает {@link Attributes} в порядке вставки. */
public final class AttributesBuilder {

    private final SequencedMap<String, AttributeValue> values = new LinkedHashMap<>();

    public static AttributesBuilder attributes() {
        return new AttributesBuilder();
    }

    public AttributesBuilder put(String key, String value) {
        return put(key, new AttributeValue.StringValue(value));
    }

    public AttributesBuilder put(String key, long value) {
        return put(key, new AttributeValue.IntValue(value));
    }

    public AttributesBuilder put(String key, AttributeValue value) {
        values.put(key, value);
        return this;
    }

    public Attributes build() {
        return new Attributes(values);
    }
}
