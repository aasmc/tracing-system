package ru.aasmc.tracing.collector.persistence;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Repository;
import ru.aasmc.tracing.collector.domain.operation.Correlation;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * Для projector поиск новых traces остаётся ordinary; valuesOf разделяет живые important ID и ordinary ID. Query
 * read использует только плоские значения уже найденных members, никакого обхода графа эта маршрутизация не делает.
 */
@Primary
@Repository
public class RoutingTraceAttributeLinks implements TraceAttributeLinks {

    private final TraceAttributeLinks ordinary;
    private final TraceAttributeLinks important;
    private final ImportantTraceMetadataRepository registry;
    private final Clock clock;

    public RoutingTraceAttributeLinks(
            @Qualifier("ordinaryTraceAttributeLinks") TraceAttributeLinks ordinary,
            @Qualifier("importantTraceAttributeLinks") TraceAttributeLinks important,
            ImportantTraceMetadataRepository registry,
            Clock clock) {
        this.ordinary = ordinary;
        this.important = important;
        this.registry = registry;
        this.clock = clock;
    }

    @Override
    public Set<TraceId> tracesWith(Collection<KeyValue> values, int limit) {
        return ordinary.tracesWith(values, limit);
    }

    @Override
    public List<Correlation> valuesOf(Collection<TraceId> traces, Collection<String> keys) {
        Map<TraceId, ImportantTraceMetadata> importantIds = registry.unexpired(traces, clock.instant());
        List<TraceId> ordinaryIds = traces.stream()
                .filter(traceId -> !importantIds.containsKey(traceId))
                .toList();
        List<Correlation> result = new ArrayList<>(ordinary.valuesOf(ordinaryIds, keys));
        result.addAll(important.valuesOf(importantIds.keySet(), keys));
        return List.copyOf(result);
    }
}
