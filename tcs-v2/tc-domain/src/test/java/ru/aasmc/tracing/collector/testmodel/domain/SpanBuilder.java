package ru.aasmc.tracing.collector.testmodel.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import ru.aasmc.tracing.collector.domain.attribute.Attributes;
import ru.aasmc.tracing.collector.domain.trace.DroppedCounts;
import ru.aasmc.tracing.collector.domain.trace.EpochNanos;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.SpanKind;
import ru.aasmc.tracing.collector.domain.trace.SpanStatus;
import ru.aasmc.tracing.collector.domain.trace.StatusCode;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * Builds valid spans. Defaults: a 1 ms sampled SERVER root span {@code GET /} at 2026-11-28T09:00:00Z with status
 * UNSET and no attributes, events or links.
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

    public static SpanBuilder aSpan() {
        return new SpanBuilder();
    }

    /** A child of {@code parent}: same trace, INTERNAL, starting with the parent. */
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
                "",
                Attributes.empty(),
                List.of(),
                List.of(),
                DroppedCounts.NONE);
    }
}
