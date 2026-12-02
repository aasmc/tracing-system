package ru.aasmc.tracing.collector.query;

import java.time.Duration;
import java.util.List;
import ru.aasmc.tracing.collector.domain.trace.TraceSummary;

/** Преобразует доменную сводку трейса в представление API. */
final class TraceSummaryViews {

    private TraceSummaryViews() {}

    static TraceSummaryView view(TraceSummary summary) {
        return new TraceSummaryView(
                summary.traceId().toHex(),
                summary.rootServiceName(),
                summary.rootSpanName(),
                summary.rootSpanFound(),
                summary.start(),
                Duration.between(summary.start(), summary.end()),
                summary.spanCount(),
                summary.errorCount(),
                List.copyOf(summary.serviceNames()));
    }
}
