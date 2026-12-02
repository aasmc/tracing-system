package ru.aasmc.tracing.collector.domain.trace;

import static ru.aasmc.tracing.collector.domain.DomainViolationException.require;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import ru.aasmc.tracing.collector.domain.ViolationCode;
import ru.aasmc.tracing.collector.domain.attribute.Attributes;

/**
 * One OTLP span: a timed operation of a trace. Stored once and never updated.
 *
 * <p>Rules: a span ending before it starts is rejected with {@code INVALID_TIME}, a span that is its own parent with
 * {@code INVALID_SPAN}. Events and links are immutable copies.
 *
 * @param traceId the trace
 * @param spanId the span
 * @param parentSpanId the parent; empty for a root span
 * @param name operation name
 * @param kind span kind
 * @param start start time
 * @param end end time, not before {@code start}
 * @param status status
 * @param flags OTLP span flags: the W3C trace flags in the lowest byte, unknown bits kept
 * @param traceState W3C {@code tracestate}; {@code ""} when there is none
 * @param attributes span attributes
 * @param events span events
 * @param links links to other spans
 * @param dropped what the producer dropped from the span
 */
public record Span(
        TraceId traceId,
        SpanId spanId,
        Optional<SpanId> parentSpanId,
        String name,
        SpanKind kind,
        EpochNanos start,
        EpochNanos end,
        SpanStatus status,
        int flags,
        String traceState,
        Attributes attributes,
        List<SpanEvent> events,
        List<SpanLink> links,
        DroppedCounts dropped) {

    public Span {
        Objects.requireNonNull(traceId, "traceId");
        Objects.requireNonNull(spanId, "spanId");
        Objects.requireNonNull(parentSpanId, "parentSpanId");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(traceState, "traceState");
        Objects.requireNonNull(attributes, "attributes");
        Objects.requireNonNull(dropped, "dropped");
        require(end.value() >= start.value(), ViolationCode.INVALID_TIME, "span " + spanId + " ends before it starts");
        require(
                !parentSpanId.equals(Optional.of(spanId)),
                ViolationCode.INVALID_SPAN,
                "span " + spanId + " is its own parent");
        events = List.copyOf(events);
        links = List.copyOf(links);
    }

    /** {@code end − start} in nanoseconds. */
    public long durationNanos() {
        return end.value() - start.value();
    }

    /** Whether the span has no parent. */
    public boolean isRoot() {
        return parentSpanId.isEmpty();
    }

    /** Whether the status code is {@code ERROR}. */
    public boolean isError() {
        return status.isError();
    }
}
