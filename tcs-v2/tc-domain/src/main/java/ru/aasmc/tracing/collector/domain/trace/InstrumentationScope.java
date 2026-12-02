package ru.aasmc.tracing.collector.domain.trace;

import java.util.Objects;
import ru.aasmc.tracing.collector.domain.attribute.Attributes;

/**
 * The instrumentation library that produced a group of spans.
 *
 * @param name library name; {@code ""} when there is none
 * @param version library version; {@code ""} when there is none
 * @param attributes scope attributes
 */
public record InstrumentationScope(String name, String version, Attributes attributes) {

    public InstrumentationScope {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(attributes, "attributes");
    }
}
