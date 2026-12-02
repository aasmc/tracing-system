package ru.aasmc.tracing.collector.domain.attribute;

import java.util.List;
import java.util.Optional;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.ArrayValue;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.BoolValue;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.BytesValue;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.DoubleValue;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.EmptyValue;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.IntValue;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.KeyValueListValue;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.StringValue;

/**
 * The canonical text forms of an attribute value, as stored in the attribute index and as search input is compared
 * against.
 *
 * <ul>
 *   <li>a string as it is;
 *   <li>a boolean as {@code true} or {@code false};
 *   <li>an integer in decimal;
 *   <li>a double as {@link Double#toString(double)}, e.g. {@code 3.0};
 *   <li>an array as the forms of its scalar elements, in order; nested arrays and maps in it are skipped;
 *   <li>a map, bytes or an empty value: none, they are not searchable.
 * </ul>
 *
 * A form longer than the given maximum length is dropped, because a value too long for the index cannot be found by
 * an exact search either way.
 */
public final class IndexedValues {

    private IndexedValues() {}

    /**
     * @param value the attribute value
     * @param maxLength the longest form kept, in characters (Unicode code points)
     * @return the forms, possibly empty
     */
    public static List<String> of(AttributeValue value, int maxLength) {
        List<AttributeValue> scalars =
                value instanceof ArrayValue(List<AttributeValue> elements) ? elements : List.of(value);
        return scalars.stream()
                .flatMap(scalar -> scalarForm(scalar).stream())
                .filter(form -> form.codePointCount(0, form.length()) <= maxLength)
                .toList();
    }

    /** The form of a scalar; empty for an array, a map, bytes or an empty value. */
    private static Optional<String> scalarForm(AttributeValue value) {
        return switch (value) {
            case StringValue(String text) -> Optional.of(text);
            case BoolValue(boolean bool) -> Optional.of(Boolean.toString(bool));
            case IntValue(long number) -> Optional.of(Long.toString(number));
            case DoubleValue(double number) -> Optional.of(Double.toString(number));
            case ArrayValue _, KeyValueListValue _, BytesValue _, EmptyValue _ -> Optional.empty();
        };
    }
}
