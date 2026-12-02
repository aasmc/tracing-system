package ru.aasmc.tracing.collector.query;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Полное представление одного трейса: обзор, все спаны и раздельно перечисленные ресурсы.
 *
 * @param traceId трейс, 32 шестнадцатеричных символа в нижнем регистре
 * @param summary обзор трейса
 * @param spans спаны по времени начала, неизменяемая копия; при обрезанном представлении — самые ранние
 * @param resources ресурсы по хешу (16 шестнадцатеричных символов), на которые ссылаются спаны; ресурс, строка
 *     которого уже удалена, в отображении отсутствует
 * @param truncated показаны не все спаны трейса, потому что их больше настроенного максимума
 */
public record TraceView(
        String traceId,
        TraceSummaryView summary,
        List<SpanView> spans,
        Map<String, ResourceView> resources,
        boolean truncated) {

    public TraceView {
        Objects.requireNonNull(traceId, "traceId");
        Objects.requireNonNull(summary, "summary");
        spans = List.copyOf(spans);
        resources = Map.copyOf(resources);
    }
}
