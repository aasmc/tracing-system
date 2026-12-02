package ru.aasmc.tracing.collector.ingest.decode;

import java.util.List;
import java.util.Objects;
import ru.aasmc.tracing.collector.domain.trace.InstrumentationScope;
import ru.aasmc.tracing.collector.domain.trace.Span;

/**
 * Спаны одной области видимости инструментации внутри ресурса.
 *
 * @param scope область видимости инструментации: имя, версия, атрибуты
 * @param spans спаны области, уже проверенные: идентификаторы допустимой длины и не нулевые, конец не раньше
 *     начала
 */
public record DecodedScopeSpans(InstrumentationScope scope, List<Span> spans) {

    public DecodedScopeSpans {
        Objects.requireNonNull(scope, "scope");
        spans = List.copyOf(spans);
    }
}
