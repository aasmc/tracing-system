package ru.aasmc.tracing.collector.domain.attribute;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * Типизированное значение атрибута: один из видов OTLP {@code AnyValue} или {@link EmptyValue}, если производитель
 * ничего не установил. Double хранятся как отправленные, включая NaN и бесконечности. Массивы и карты —
 * неизменяемые копии без элементов {@code null}.
 */
public sealed interface AttributeValue {

    record StringValue(String value) implements AttributeValue {

        public StringValue {
            Objects.requireNonNull(value, "value");
        }
    }

    record BoolValue(boolean value) implements AttributeValue {}

    record IntValue(long value) implements AttributeValue {}

    record DoubleValue(double value) implements AttributeValue {}

    /** Элементы любого вида, включая вложенные массивы и карты. */
    record ArrayValue(List<AttributeValue> values) implements AttributeValue {

        public ArrayValue {
            values = List.copyOf(values);
        }
    }

    /** Вложенная карта, в порядке производителя. */
    record KeyValueListValue(Attributes values) implements AttributeValue {

        public KeyValueListValue {
            Objects.requireNonNull(values, "values");
        }
    }

    /** Значение без содержимого: OTLP допускает {@code AnyValue} без установленных полей. */
    record EmptyValue() implements AttributeValue {}

    /** Сырые байты. Равенство и хеш-код по содержимому; массив копируется при передаче и получении. */
    record BytesValue(byte[] value) implements AttributeValue {

        public BytesValue {
            value = value.clone();
        }

        @Override
        public byte[] value() {
            return value.clone();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof BytesValue that && Arrays.equals(value, that.value);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(value);
        }

        /** Байты в шестнадцатеричном виде нижнего регистра, например {@code BytesValue[0102ff]}. */
        @Override
        public String toString() {
            return "BytesValue[" + HexFormat.of().formatHex(value) + "]";
        }
    }
}
