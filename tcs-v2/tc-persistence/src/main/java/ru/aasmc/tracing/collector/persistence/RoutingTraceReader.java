package ru.aasmc.tracing.collector.persistence;

import java.time.Clock;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Repository;
import ru.aasmc.tracing.collector.domain.trace.ResourceHash;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * Маршрутизирует чтение по живому important registry. Спаны трейса берутся ровно из одного хранилища, поэтому в
 * первый час копии не складываются. Span ID требует поиска в обоих индексах до определения trace ID; совпадения
 * дедуплицируются по трейсу с приоритетом important. Ресурсы читаются сначала из important, ordinary добирает лишь
 * отсутствующие хеши.
 */
@Primary
@Repository
public class RoutingTraceReader implements TraceReader {

    private final TraceReader ordinary;
    private final TraceReader important;
    private final ImportantTraceMetadataRepository registry;
    private final Clock clock;

    public RoutingTraceReader(
            @Qualifier("ordinaryTraceReader") TraceReader ordinary,
            @Qualifier("importantTraceReader") TraceReader important,
            ImportantTraceMetadataRepository registry,
            Clock clock) {
        this.ordinary = ordinary;
        this.important = important;
        this.registry = registry;
        this.clock = clock;
    }

    @Override
    public List<SpanRow> spans(TraceId traceId, int limit) {
        return registry.findUnexpired(traceId, clock.instant()).isPresent()
                ? important.spans(traceId, limit)
                : ordinary.spans(traceId, limit);
    }

    @Override
    public List<ResourceRow> resources(Collection<ResourceHash> hashes) {
        Map<ResourceHash, ResourceRow> result = new HashMap<>();
        important.resources(hashes).forEach(row -> result.put(new ResourceHash(row.hash()), row));
        ordinary.resources(hashes).forEach(row -> result.putIfAbsent(new ResourceHash(row.hash()), row));
        return List.copyOf(result.values());
    }

    @Override
    public List<SpanMatch> tracesContainingSpan(SpanId spanId, int limit) {
        Map<TraceId, SpanMatch> matches = new HashMap<>();
        important.tracesContainingSpan(spanId, limit).forEach(match -> matches.put(match.traceId(), match));
        ordinary.tracesContainingSpan(spanId, limit).forEach(match -> matches.putIfAbsent(match.traceId(), match));
        return matches.values().stream()
                .sorted(Comparator.comparing(SpanMatch::start)
                        .reversed()
                        .thenComparing(match -> match.traceId().toUuid(), Comparator.reverseOrder()))
                .limit(limit)
                .toList();
    }
}
