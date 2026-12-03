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
 * Канонические текстовые формы значения атрибута, как они хранятся в индексе атрибутов и как с ними сравнивается
 * поисковый ввод.
 *
 * <ul>
 *   <li>строка — как есть;
 *   <li>булево — как {@code true} или {@code false};
 *   <li>целое число — в десятичной записи;
 *   <li>double — как {@link Double#toString(double)}, например {@code 3.0};
 *   <li>массив — как формы его скалярных элементов по порядку; вложенные массивы и карты в нём пропускаются;
 *   <li>карта, байты или пустое значение: нет, они не ищутся.
 * </ul>
 *
 * Форма, превышающая заданную максимальную длину, отбрасывается, потому что значение, слишком длинное для индекса,
 * всё равно не может быть найдено точным поиском.
 */
public final class IndexedValues {

    private IndexedValues() {}

    /**
     * @param value значение атрибута
     * @param maxLength самая длинная сохраняемая форма в символах (кодовых точках Unicode)
     * @return формы, возможно пустой список
     */
    public static List<String> of(AttributeValue value, int maxLength) {
        return scalars(value).stream()
                .flatMap(scalar -> scalarForm(scalar).stream())
                .filter(form -> form.codePointCount(0, form.length()) <= maxLength)
                .toList();
    }

    /**
     * Число форм значения, которые {@link #of} отбросит из-за превышения {@code maxLength}: такие значения
     * точным поиском не находятся, но вызывающий может захотеть посчитать их отдельно.
     *
     * @param value значение атрибута
     * @param maxLength самая длинная сохраняемая форма в символах (кодовых точках Unicode)
     * @return число отброшенных по длине форм, возможно ноль
     */
    public static int tooLong(AttributeValue value, int maxLength) {
        return (int) scalars(value).stream()
                .flatMap(scalar -> scalarForm(scalar).stream())
                .filter(form -> form.codePointCount(0, form.length()) > maxLength)
                .count();
    }

    private static List<AttributeValue> scalars(AttributeValue value) {
        return value instanceof ArrayValue(List<AttributeValue> elements) ? elements : List.of(value);
    }

    /** Форма скаляра; пусто для массива, карты, байтов или пустого значения. */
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
