package ru.aasmc.opentelemetrydemo.testmodel;

import static org.awaitility.Awaitility.await;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.time.Duration;

public final class TracingProbe {

    private TracingProbe() {}

    public static SpanData capture(SpanCapture capture, Tracer tracer, String spanName) {
        Span span = tracer.spanBuilder(spanName).startSpan();
        span.end();
        return await().atMost(Duration.ofSeconds(5))
                .until(
                        () -> capture.finishedSpans().stream()
                                .filter(candidate -> candidate.getName().equals(spanName))
                                .findFirst()
                                .orElse(null),
                        value -> value != null);
    }
}
