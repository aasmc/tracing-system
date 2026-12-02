package ru.aasmc.tracing.collector.domain.trace;

import java.util.Objects;
import ru.aasmc.tracing.collector.domain.attribute.Attributes;

/**
 * То, что произошло во время спана, например исключение.
 *
 * @param name имя события
 * @param time когда оно произошло
 * @param attributes атрибуты события
 * @param droppedAttributes атрибуты, отброшенные производителем из события
 */
public record SpanEvent(String name, EpochNanos time, Attributes attributes, long droppedAttributes) {

    public SpanEvent {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(time, "time");
        Objects.requireNonNull(attributes, "attributes");
    }
}
