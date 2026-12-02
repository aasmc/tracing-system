package ru.aasmc.tracing.collector.query;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Один атрибут с типизированным значением, как его видит клиент API.
 *
 * <p>Значение имеет форму JSON: строка для {@code string}, булево для {@code bool}, десятичная строка для
 * {@code int} (64-битные целые не помещаются в число JavaScript без потерь), число для {@code double} (значения
 * {@code NaN} и бесконечности хранятся строками и потому читаются обратно как {@code string}), список таких же
 * значений для {@code array}, отображение ключ-значение для {@code kvlist} и строка base64 для {@code bytes}.
 * Атрибут, у которого продюсер не задал значение, приходит с типом {@code empty} и значением {@code null}.
 *
 * @param key ключ атрибута
 * @param type один из {@code string}, {@code bool}, {@code int}, {@code double}, {@code array}, {@code kvlist},
 *     {@code bytes}, {@code empty}
 * @param value значение в форме, описанной выше, или {@code null}
 */
public record AttributeView(
        String key, String type, @Nullable Object value) {

    public AttributeView {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(type, "type");
    }
}
