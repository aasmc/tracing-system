package ru.aasmc.tracing.collector.domain.trace;

import static ru.aasmc.tracing.collector.domain.DomainViolationException.require;

import java.time.Instant;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.SortedSet;
import java.util.TreeSet;
import ru.aasmc.tracing.collector.domain.ViolationCode;

/**
 * Overview of a trace: its root, time bounds, counters and services.
 *
 * <p>The root is the earliest-starting span without a parent; between spans starting at the same time, the one with
 * the smaller span id. A trace can lack such a span, because its root has not arrived yet or has already expired; then
 * the earliest span by the same order stands in for the root and {@code rootSpanFound} is {@code false}.
 *
 * @param traceId the trace
 * @param rootServiceName service of the root
 * @param rootSpanName name of the root
 * @param rootSpanFound whether the root is a span without a parent
 * @param start earliest span start
 * @param end latest span end
 * @param spanCount number of spans
 * @param errorCount number of spans with status {@code ERROR}
 * @param serviceNames services of all spans, sorted, immutable
 */
public record TraceSummary(
        TraceId traceId,
        String rootServiceName,
        String rootSpanName,
        boolean rootSpanFound,
        Instant start,
        Instant end,
        int spanCount,
        int errorCount,
        SortedSet<String> serviceNames) {

    private static final Comparator<SpanWithService> ROOT_ORDER = Comparator.comparingLong(
                    (SpanWithService candidate) -> candidate.span().start().value())
            .thenComparing(candidate -> candidate.span().spanId());

    public TraceSummary {
        Objects.requireNonNull(traceId, "traceId");
        Objects.requireNonNull(rootServiceName, "rootServiceName");
        Objects.requireNonNull(rootSpanName, "rootSpanName");
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        serviceNames = Collections.unmodifiableSortedSet(new TreeSet<>(serviceNames));
    }

    /**
     * The summary of the given spans, which may be any subset of one trace, in any order.
     *
     * @throws ru.aasmc.tracing.collector.domain.DomainViolationException {@code INVALID_TRACE_SUMMARY} if
     *     {@code spans} is empty or mixes traces
     */
    public static TraceSummary of(List<SpanWithService> spans) {
        require(!spans.isEmpty(), ViolationCode.INVALID_TRACE_SUMMARY, "no spans");
        TraceId traceId = spans.getFirst().span().traceId();
        require(
                spans.stream().allMatch(candidate -> candidate.span().traceId().equals(traceId)),
                ViolationCode.INVALID_TRACE_SUMMARY,
                "spans of several traces");
        SpanWithService earliestParentless = spans.stream()
                .filter(candidate -> candidate.span().isRoot())
                .min(ROOT_ORDER)
                .orElse(null);
        SpanWithService root = earliestParentless != null
                ? earliestParentless
                : spans.stream().min(ROOT_ORDER).orElseThrow();
        SortedSet<String> serviceNames = new TreeSet<>();
        spans.forEach(candidate -> serviceNames.add(candidate.serviceName()));
        return new TraceSummary(
                traceId,
                root.serviceName(),
                root.span().name(),
                earliestParentless != null,
                spans.stream()
                        .map(candidate -> candidate.span().start().toInstant())
                        .min(Comparator.naturalOrder())
                        .orElseThrow(),
                spans.stream()
                        .map(candidate -> candidate.span().end().toInstant())
                        .max(Comparator.naturalOrder())
                        .orElseThrow(),
                spans.size(),
                (int) spans.stream()
                        .filter(candidate -> candidate.span().isError())
                        .count(),
                serviceNames);
    }
}
