package ru.aasmc.tracing.collector.testmodel.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import ru.aasmc.tracing.collector.domain.attribute.Attributes;
import ru.aasmc.tracing.collector.domain.trace.DroppedCounts;
import ru.aasmc.tracing.collector.domain.trace.EpochNanos;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.domain.trace.SpanEvent;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.SpanKind;
import ru.aasmc.tracing.collector.domain.trace.SpanLink;
import ru.aasmc.tracing.collector.domain.trace.SpanStatus;
import ru.aasmc.tracing.collector.domain.trace.StatusCode;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * Собирает корректные спаны. Значения по умолчанию: спан SERVER с флагом sampled, длительностью 1 мс, корневой,
 * {@code GET /}, в момент 2026-11-28T09:00:00Z, со статусом UNSET и без атрибутов, событий и связей.
 */
public final class SpanBuilder {

    private TraceId traceId = DomainIds.traceId("0af7651916cd43dd8448eb211c80319c");
    private SpanId spanId = DomainIds.spanId("b7ad6b7169203331");
    private Optional<SpanId> parentSpanId = Optional.empty();
    private String name = "GET /";
    private SpanKind kind = SpanKind.SERVER;
    private Instant start = Instant.parse("2026-11-28T09:00:00Z");
    private Duration duration = Duration.ofMillis(1);
    private SpanStatus status = SpanStatus.UNSET;
    private String traceState = "";
    private Attributes attributes = Attributes.empty();
    private List<SpanEvent> events = List.of();
    private List<SpanLink> links = List.of();
    private DroppedCounts dropped = DroppedCounts.NONE;

    public static SpanBuilder aSpan() {
        return new SpanBuilder();
    }

    /** Потомок {@code parent}: тот же трейс, INTERNAL, начинается вместе с родителем. */
    public static SpanBuilder aChildOf(Span parent, String spanIdHex) {
        return aSpan().traceId(parent.traceId())
                .spanId(spanIdHex)
                .parent(parent.spanId())
                .kind(SpanKind.INTERNAL)
                .start(parent.start().toInstant());
    }

    public SpanBuilder traceId(TraceId value) {
        traceId = value;
        return this;
    }

    public SpanBuilder spanId(String hex) {
        spanId = DomainIds.spanId(hex);
        return this;
    }

    public SpanBuilder parent(SpanId value) {
        parentSpanId = Optional.of(value);
        return this;
    }

    public SpanBuilder name(String value) {
        name = value;
        return this;
    }

    public SpanBuilder kind(SpanKind value) {
        kind = value;
        return this;
    }

    public SpanBuilder start(Instant value) {
        start = value;
        return this;
    }

    public SpanBuilder duration(Duration value) {
        duration = value;
        return this;
    }

    public SpanBuilder error() {
        status = new SpanStatus(StatusCode.ERROR, "failed");
        return this;
    }

    public SpanBuilder status(SpanStatus value) {
        status = value;
        return this;
    }

    public SpanBuilder traceState(String value) {
        traceState = value;
        return this;
    }

    public SpanBuilder attributes(Attributes value) {
        attributes = value;
        return this;
    }

    public SpanBuilder events(List<SpanEvent> value) {
        events = value;
        return this;
    }

    public SpanBuilder links(List<SpanLink> value) {
        links = value;
        return this;
    }

    public SpanBuilder dropped(DroppedCounts value) {
        dropped = value;
        return this;
    }

    public Span build() {
        EpochNanos startNanos = TestTime.at(start);
        return new Span(
                traceId,
                spanId,
                parentSpanId,
                name,
                kind,
                startNanos,
                new EpochNanos(startNanos.value() + duration.toNanos()),
                status,
                1,
                traceState,
                attributes,
                events,
                links,
                dropped);
    }
}
