package ru.aasmc.tracing.collector.domain.attribute;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * A typed attribute value: one of the OTLP {@code AnyValue} kinds, or {@link EmptyValue} when the producer set none.
 * Doubles are kept as sent, including NaN and infinities. Arrays and maps are immutable copies without {@code null}
 * elements.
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

    /** Elements of any kind, including nested arrays and maps. */
    record ArrayValue(List<AttributeValue> values) implements AttributeValue {

        public ArrayValue {
            values = List.copyOf(values);
        }
    }

    /** A nested map, in the producer's order. */
    record KeyValueListValue(Attributes values) implements AttributeValue {

        public KeyValueListValue {
            Objects.requireNonNull(values, "values");
        }
    }

    /** A value without content: OTLP allows an {@code AnyValue} with none of its fields set. */
    record EmptyValue() implements AttributeValue {}

    /** Raw bytes. Equality and hash code are by content; the array is copied in and out. */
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

        /** The bytes in lowercase hex, e.g. {@code BytesValue[0102ff]}. */
        @Override
        public String toString() {
            return "BytesValue[" + HexFormat.of().formatHex(value) + "]";
        }
    }
}
