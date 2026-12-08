package ru.aasmc.tracing.collector.persistence;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Repository;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.domain.trace.TraceSummary;

/** Разделяет пакет сводок по живому registry и вызывает ровно один адаптер для каждого trace ID. */
@Primary
@Repository
public class RoutingTraceSummaryRepository implements TraceSummaryRepository {

    private final TraceSummaryRepository ordinary;
    private final TraceSummaryRepository important;
    private final ImportantTraceMetadataRepository registry;
    private final Clock clock;

    public RoutingTraceSummaryRepository(
            @Qualifier("ordinaryTraceSummaryRepository") TraceSummaryRepository ordinary,
            @Qualifier("importantTraceSummaryRepository") TraceSummaryRepository important,
            ImportantTraceMetadataRepository registry,
            Clock clock) {
        this.ordinary = ordinary;
        this.important = important;
        this.registry = registry;
        this.clock = clock;
    }

    @Override
    public List<TraceSummary> summaries(Collection<TraceId> traceIds) {
        Map<TraceId, ImportantTraceMetadata> importantIds = registry.unexpired(traceIds, clock.instant());
        List<TraceId> ordinaryIds = traceIds.stream()
                .filter(traceId -> !importantIds.containsKey(traceId))
                .toList();
        List<TraceSummary> result = new ArrayList<>(ordinary.summaries(ordinaryIds));
        result.addAll(important.summaries(importantIds.keySet()));
        return List.copyOf(result);
    }
}
