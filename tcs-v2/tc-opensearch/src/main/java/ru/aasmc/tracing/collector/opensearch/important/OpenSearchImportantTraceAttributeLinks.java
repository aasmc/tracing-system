package ru.aasmc.tracing.collector.opensearch.important;

import java.time.Clock;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import ru.aasmc.tracing.collector.domain.operation.Correlation;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchTraceAttributeLinks;
import ru.aasmc.tracing.collector.persistence.ImportantTraceMetadataRepository;
import ru.aasmc.tracing.collector.persistence.TraceAttributeLinks;

/** Читает important correlations только для live registry и сохраняет плоскую batch-модель без N+1 valuesOf. */
public final class OpenSearchImportantTraceAttributeLinks implements TraceAttributeLinks {

    private final OpenSearchTraceAttributeLinks delegate;
    private final ImportantTraceMetadataRepository registry;
    private final Clock clock;

    /** Создаёт links reader поверх permanent attribute index и realtime registry. */
    public OpenSearchImportantTraceAttributeLinks(
            OpenSearchQueryExecutor executor, ImportantTraceMetadataRepository registry, Clock clock, String prefix) {
        this.delegate = new OpenSearchTraceAttributeLinks(executor, prefix, "important-attribute");
        this.registry = registry;
        this.clock = clock;
    }

    /** Возвращает только live кандидатов; основной operation walk по-прежнему начинается с ordinary адаптера. */
    @Override
    public Set<TraceId> tracesWith(Collection<KeyValue> values, int limit) {
        Set<TraceId> candidates = delegate.tracesWith(values, limit);
        return candidates.stream()
                .filter(registry.unexpired(candidates, clock.instant())::containsKey)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /** Отсекает expired/DELETING до чтения attributes и возвращает correlations одним search_after потоком. */
    @Override
    public List<Correlation> valuesOf(Collection<TraceId> traces, Collection<String> keys) {
        List<TraceId> live =
                registry.unexpired(traces, clock.instant()).keySet().stream().toList();
        return delegate.valuesOf(live, keys);
    }
}
