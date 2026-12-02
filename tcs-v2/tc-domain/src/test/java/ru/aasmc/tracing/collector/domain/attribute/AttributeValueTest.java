package ru.aasmc.tracing.collector.domain.attribute;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.ArrayValue;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.BytesValue;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.DoubleValue;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.IntValue;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.KeyValueListValue;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.StringValue;

class AttributeValueTest {

    @Test
    @DisplayName("байты равны по содержимому и печатаются hex'ом")
    void given_equalBytes_when_compared_then_equal() {
        BytesValue value = new BytesValue(new byte[] {1, 2, (byte) 0xff});

        assertThat(value).isEqualTo(new BytesValue(new byte[] {1, 2, (byte) 0xff}));
        assertThat(value).hasSameHashCodeAs(new BytesValue(new byte[] {1, 2, (byte) 0xff}));
        assertThat(value).isNotEqualTo(new BytesValue(new byte[] {1, 2}));
        assertThat(value.toString()).isEqualTo("BytesValue[0102ff]");
    }

    @Test
    @DisplayName("байты копируются на входе и выходе, поэтому значение измениться не может")
    void given_bytes_when_arraysChanged_then_valueUnchanged() {
        byte[] input = {1, 2, 3};
        BytesValue value = new BytesValue(input);

        input[0] = 9;
        value.value()[1] = 9;

        assertThat(value.value()).containsExactly(1, 2, 3);
    }

    @Test
    @DisplayName("массив — неизменяемая копия своих элементов")
    void given_mutableList_when_arrayBuilt_then_copied() {
        List<AttributeValue> elements = new ArrayList<>(List.of(new StringValue("a"), new IntValue(1)));
        ArrayValue array = new ArrayValue(elements);

        elements.clear();

        assertThat(array.values()).containsExactly(new StringValue("a"), new IntValue(1));
        assertThatThrownBy(() -> array.values().add(new IntValue(2))).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("null-строки, элементы массивов и карты отклоняются")
    void given_nulls_when_built_then_rejected() {
        assertThatThrownBy(() -> new StringValue(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ArrayValue(Arrays.asList(new IntValue(1), null)))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new KeyValueListValue(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new BytesValue(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("double хранятся как присланы, включая NaN")
    void given_nan_when_built_then_kept() {
        assertThat(new DoubleValue(Double.NaN).value()).isNaN();
    }
}
