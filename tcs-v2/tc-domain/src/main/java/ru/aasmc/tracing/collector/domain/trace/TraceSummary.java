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
 * Обзор трейса: его корень, временные границы, счётчики и сервисы.
 *
 * <p>Корень — это начавшийся раньше всех спан без родителя; среди спанов, начавшихся одновременно, — тот, у кого
 * меньше span id. Трейс может не иметь такого спана, потому что его корень ещё не пришёл или уже истёк; тогда корень
 * заменяет самый ранний спан по тому же порядку, а {@code rootSpanFound} равно {@code false}.
 *
 * @param traceId трейс
 * @param rootServiceName сервис корня
 * @param rootSpanName имя корня
 * @param rootSpanFound является ли корень спаном без родителя
 * @param start самое раннее начало спана
 * @param end самое позднее окончание спана
 * @param spanCount число спанов
 * @param errorCount число спанов со статусом {@code ERROR}
 * @param serviceNames сервисы всех спанов, отсортированные, неизменяемые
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
     * Обзор переданных спанов, которые могут быть любым подмножеством одного трейса в любом порядке.
     *
     * @throws ru.aasmc.tracing.collector.domain.DomainViolationException {@code INVALID_TRACE_SUMMARY}, если
     *     {@code spans} пуст или смешивает трейсы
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
