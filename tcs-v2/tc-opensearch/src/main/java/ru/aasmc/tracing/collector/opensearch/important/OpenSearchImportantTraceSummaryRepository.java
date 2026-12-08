package ru.aasmc.tracing.collector.opensearch.important;

import java.time.Clock;
import java.util.Collection;
import java.util.List;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.domain.trace.TraceSummary;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchTraceSummaryRepository;
import ru.aasmc.tracing.collector.persistence.ImportantTraceMetadataRepository;
import ru.aasmc.tracing.collector.persistence.TraceSummaryRepository;

/** Вычисляет summaries только для live registry, затем переиспользует точный streaming accumulator Phase3. */
public final class OpenSearchImportantTraceSummaryRepository implements TraceSummaryRepository {

    private final OpenSearchTraceSummaryRepository delegate;
    private final ImportantTraceMetadataRepository registry;
    private final Clock clock;

    /** Создаёт important summaries поверх permanent span index и realtime registry. */
    public OpenSearchImportantTraceSummaryRepository(
            OpenSearchQueryExecutor executor, ImportantTraceMetadataRepository registry, Clock clock, String prefix) {
        this.delegate = new OpenSearchTraceSummaryRepository(executor, prefix, "important-span");
        this.registry = registry;
        this.clock = clock;
    }

    /** Исключает expired/DELETING до чтения spans, поэтому orphaned children не образуют видимую сводку. */
    @Override
    public List<TraceSummary> summaries(Collection<TraceId> traceIds) {
        List<TraceId> live =
                registry.unexpired(traceIds, clock.instant()).keySet().stream().toList();
        return delegate.summaries(live);
    }
}
