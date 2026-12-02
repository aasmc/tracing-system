package ru.aasmc.tracing.collector.query;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Одно событие спана.
 *
 * @param name имя события
 * @param time когда произошло событие
 * @param attributes атрибуты события, неизменяемая копия
 */
public record EventView(String name, Instant time, List<AttributeView> attributes) {

    public EventView {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(time, "time");
        attributes = List.copyOf(attributes);
    }
}
