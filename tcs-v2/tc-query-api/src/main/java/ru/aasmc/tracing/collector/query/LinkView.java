package ru.aasmc.tracing.collector.query;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Одна ссылка спана на спан другого трейса.
 *
 * @param traceId трейс, на который указывает ссылка, 32 шестнадцатеричных символа в нижнем регистре
 * @param spanId спан, на который указывает ссылка, 16 шестнадцатеричных символов в нижнем регистре
 * @param traceState tracestate W3C связанного трейса или {@code null}, если его нет
 * @param attributes атрибуты ссылки, неизменяемая копия
 */
public record LinkView(
        String traceId, String spanId, @Nullable String traceState, List<AttributeView> attributes) {

    public LinkView {
        Objects.requireNonNull(traceId, "traceId");
        Objects.requireNonNull(spanId, "spanId");
        attributes = List.copyOf(attributes);
    }
}
