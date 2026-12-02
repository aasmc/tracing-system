package ru.aasmc.tracing.collector.domain.attribute;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.SequencedMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.IntValue;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.StringValue;

class AttributesTest {

    @Test
    @DisplayName("keeps the producer's order and is a copy that cannot change")
    void given_orderedMap_when_built_then_orderKeptAndCopied() {
        SequencedMap<String, AttributeValue> values = new LinkedHashMap<>();
        values.put("z", new StringValue("last-alphabetically"));
        values.put("a", new IntValue(1));
        Attributes attributes = new Attributes(values);

        values.put("b", new IntValue(2));

        assertThat(attributes.values().keySet()).containsExactly("z", "a");
        assertThatThrownBy(() -> attributes.values().put("c", new IntValue(3)))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("looks a value up by key")
    void given_attributes_when_get_then_valueOrEmpty() {
        SequencedMap<String, AttributeValue> values = new LinkedHashMap<>();
        values.put("user_id", new StringValue("u-42"));
        Attributes attributes = new Attributes(values);

        assertThat(attributes.get("user_id")).contains(new StringValue("u-42"));
        assertThat(attributes.get("client_id")).isEmpty();
        assertThat(Attributes.empty().values()).isEmpty();
    }

    @Test
    @DisplayName("rejects null keys and values")
    void given_nullKeyOrValue_when_built_then_rejected() {
        SequencedMap<String, AttributeValue> nullKey = new LinkedHashMap<>();
        nullKey.put(null, new IntValue(1));
        SequencedMap<String, AttributeValue> nullValue = new LinkedHashMap<>();
        nullValue.put("a", null);

        assertThatThrownBy(() -> new Attributes(nullKey)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Attributes(nullValue)).isInstanceOf(NullPointerException.class);
    }
}
