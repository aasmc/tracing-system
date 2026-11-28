package ru.aasmc.tracing.starter;

import static io.opentelemetry.api.common.AttributeKey.booleanArrayKey;
import static io.opentelemetry.api.common.AttributeKey.doubleArrayKey;
import static io.opentelemetry.api.common.AttributeKey.longArrayKey;
import static io.opentelemetry.api.common.AttributeKey.stringArrayKey;
import static io.opentelemetry.api.common.AttributeKey.stringKey;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.testing.trace.TestSpanData;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.LinkData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.data.StatusData;
import java.util.List;

/** Finished spans for encoder and exporter tests, built without a tracer. */
final class SpanDataFixtures {

    static final String TRACE_FIRST_FACTOR = "4bf92f3577b34da6a3ce929d0e0e4736";
    static final String TRACE_SECOND_FACTOR = "0af7651916cd43dd8448eb211c80319c";
    static final String LINKED_TRACE = "b7ad6b7169203331b7ad6b7169203331";
    static final String ROOT_SPAN = "00f067aa0ba902b7";
    static final String CHILD_SPAN = "00f067aa0ba902b8";
    static final String OTHER_RESOURCE_SPAN = "00f067aa0ba902b9";
    static final String LINKED_SPAN = "b7ad6b7169203331";

    static final long START_NANOS = 1_764_316_800_123_456_789L;
    static final long END_NANOS = 1_764_316_800_223_456_789L;
    static final long EVENT_NANOS = 1_764_316_800_150_000_001L;

    static final Resource GATEWAY = Resource.create(
            Attributes.of(stringKey("service.name"), "idp-gateway"), "https://opentelemetry.io/schemas/1.24.0");
    static final Resource AUTH_SERVICE = Resource.create(Attributes.of(stringKey("service.name"), "idp-auth-service"));
    static final InstrumentationScopeInfo WEB_SCOPE = InstrumentationScopeInfo.builder("io.opentelemetry.web")
            .setVersion("1.0")
            .setSchemaUrl("https://opentelemetry.io/schemas/1.24.0")
            .setAttributes(Attributes.of(stringKey("scope.kind"), "server"))
            .build();
    static final InstrumentationScopeInfo JDBC_SCOPE = InstrumentationScopeInfo.create("io.opentelemetry.jdbc");

    /** One attribute of each of the eight OTLP attribute types, with edge values. */
    static final Attributes EVERY_ATTRIBUTE_TYPE = Attributes.builder()
            .put("user_id", "u-42")
            .put("cache.hit", true)
            .put("otp.attempt", Long.MAX_VALUE)
            .put("ratio", 3.0)
            .put(stringArrayKey("roles"), List.of("admin", "user"))
            .put(booleanArrayKey("flags"), List.of(true, false))
            .put(longArrayKey("codes"), List.of(1L, -2L))
            .put(doubleArrayKey("weights"), List.of(1.5, Double.NaN))
            .build();

    private SpanDataFixtures() {}

    /**
     * A root span with every field set: attributes of every type, an event, a link, dropped counts, an error status
     * and a trace state.
     */
    static SpanData rootSpanWithEveryField() {
        return TestSpanData.builder()
                .setSpanContext(SpanContext.create(
                        TRACE_FIRST_FACTOR,
                        ROOT_SPAN,
                        TraceFlags.getSampled(),
                        TraceState.builder().put("vendor", "idp").build()))
                .setParentSpanContext(SpanContext.getInvalid())
                .setResource(GATEWAY)
                .setInstrumentationScopeInfo(WEB_SCOPE)
                .setName("POST /login/first-factor")
                .setKind(SpanKind.SERVER)
                .setStartEpochNanos(START_NANOS)
                .setEndEpochNanos(END_NANOS)
                .setAttributes(EVERY_ATTRIBUTE_TYPE)
                .setTotalAttributeCount(EVERY_ATTRIBUTE_TYPE.size() + 2)
                .setEvents(List.of(EventData.create(
                        EVENT_NANOS, "exception", Attributes.of(stringKey("exception.type"), "OtpExpired"))))
                .setTotalRecordedEvents(3)
                .setLinks(List.of(LinkData.create(
                        SpanContext.create(LINKED_TRACE, LINKED_SPAN, TraceFlags.getDefault(), TraceState.getDefault()),
                        Attributes.of(stringKey("link.reason"), "retry"))))
                .setTotalRecordedLinks(1)
                .setStatus(StatusData.create(StatusCode.ERROR, "OTP expired"))
                .setHasEnded(true)
                .build();
    }

    /** A minimal finished span of {@code traceId} with the given parent, resource, scope and attributes. */
    static SpanData span(
            String traceId,
            String spanId,
            String parentSpanId,
            Resource resource,
            InstrumentationScopeInfo scope,
            Attributes attributes) {
        return TestSpanData.builder()
                .setSpanContext(SpanContext.create(traceId, spanId, TraceFlags.getSampled(), TraceState.getDefault()))
                .setParentSpanContext(
                        parentSpanId == null
                                ? SpanContext.getInvalid()
                                : SpanContext.create(
                                        traceId, parentSpanId, TraceFlags.getSampled(), TraceState.getDefault()))
                .setResource(resource)
                .setInstrumentationScopeInfo(scope)
                .setName("span-" + spanId)
                .setKind(SpanKind.INTERNAL)
                .setStartEpochNanos(START_NANOS)
                .setEndEpochNanos(END_NANOS)
                .setAttributes(attributes)
                .setTotalAttributeCount(attributes.size())
                .setStatus(StatusData.unset())
                .setHasEnded(true)
                .build();
    }

    /** A minimal finished span with only the given attributes. */
    static SpanData span(String traceId, String spanId, Attributes attributes) {
        return span(traceId, spanId, null, GATEWAY, WEB_SCOPE, attributes);
    }
}
