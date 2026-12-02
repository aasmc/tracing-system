package ru.aasmc.tracing.collector.domain.trace;

import java.util.Objects;

/**
 * Спан вместе с именем сервиса, породившего его.
 *
 * @param serviceName имя сервиса ресурса спана
 * @param span спан
 */
public record SpanWithService(String serviceName, Span span) {

    public SpanWithService {
        Objects.requireNonNull(serviceName, "serviceName");
        Objects.requireNonNull(span, "span");
    }
}
