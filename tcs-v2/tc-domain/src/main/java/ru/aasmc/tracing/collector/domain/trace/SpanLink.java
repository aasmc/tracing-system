package ru.aasmc.tracing.collector.domain.trace;

import java.util.Objects;
import ru.aasmc.tracing.collector.domain.attribute.Attributes;

/**
 * A link from a span to another span, possibly in another trace (e.g. a batch job linking the requests it handles).
 * OpenTelemetry also records links to an invalid (all-zero) span context; such a link has no span to point to, so it
 * is not represented here and counts as a dropped link of its span.
 *
 * @param traceId trace of the linked span
 * @param spanId the linked span
 * @param traceState W3C {@code tracestate} of the link; {@code ""} when there is none
 * @param attributes link attributes
 * @param droppedAttributes attributes the producer dropped from the link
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
