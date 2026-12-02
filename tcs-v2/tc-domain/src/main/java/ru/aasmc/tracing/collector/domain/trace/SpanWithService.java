package ru.aasmc.tracing.collector.domain.trace;

import java.util.Objects;

/**
 * A span together with the name of the service that produced it.
 *
 * @param serviceName service name of the span's resource
 * @param span the span
 */
public record SpanWithService(String serviceName, Span span) {

    public SpanWithService {
        Objects.requireNonNull(serviceName, "serviceName");
        Objects.requireNonNull(span, "span");
    }
}
