package ru.aasmc.tracing.collector.domain.trace;

import java.util.Objects;
import ru.aasmc.tracing.collector.domain.attribute.Attributes;

/**
 * Связь спана с другим спаном, возможно в другом трейсе (например, пакетное задание связывает обрабатываемые им
 * запросы). OpenTelemetry также фиксирует связи с недопустимым (состоящим из нулей) контекстом спана; у такой связи
 * нет спана, на который можно указать, поэтому она не представлена здесь и считается отброшенной связью своего спана.
 *
 * @param traceId трейс связанного спана
 * @param spanId связанный спан
 * @param traceState W3C {@code tracestate} связи; {@code ""}, если его нет
 * @param attributes атрибуты связи
 * @param droppedAttributes атрибуты, отброшенные производителем из связи
 */
public record SpanLink(
        TraceId traceId, SpanId spanId, String traceState, Attributes attributes, long droppedAttributes) {

    public SpanLink {
        Objects.requireNonNull(traceId, "traceId");
        Objects.requireNonNull(spanId, "spanId");
        Objects.requireNonNull(traceState, "traceState");
        Objects.requireNonNull(attributes, "attributes");
    }
}
