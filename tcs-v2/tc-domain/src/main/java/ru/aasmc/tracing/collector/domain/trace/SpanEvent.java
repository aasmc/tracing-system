package ru.aasmc.tracing.collector.domain.trace;

import java.util.Objects;
import ru.aasmc.tracing.collector.domain.attribute.Attributes;

/**
 * Something that happened during a span, e.g. an exception.
 *
 * @param name event name
 * @param time when it happened
 * @param attributes event attributes
 * @param droppedAttributes attributes the producer dropped from the event
 */
public record SpanEvent(String name, EpochNanos time, Attributes attributes, long droppedAttributes) {

    public SpanEvent {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(time, "time");
        Objects.requireNonNull(attributes, "attributes");
    }
}
