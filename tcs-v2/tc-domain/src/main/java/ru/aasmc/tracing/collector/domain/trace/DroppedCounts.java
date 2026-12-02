package ru.aasmc.tracing.collector.domain.trace;

/**
 * How many attributes, events and links the producer dropped from a span because of its own limits. The counts are
 * {@code long} because OTLP sends them as unsigned 32-bit numbers.
 *
 * @param attributes dropped attributes
 * @param events dropped events
 * @param links dropped links
 */
public record DroppedCounts(long attributes, long events, long links) {

    public static final DroppedCounts NONE = new DroppedCounts(0, 0, 0);
}
