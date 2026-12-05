package ru.aasmc.tracing.collector.query;

import java.time.Duration;
import java.util.List;
import ru.aasmc.tracing.collector.domain.trace.TraceSummary;
import ru.aasmc.tracing.collector.persistence.ImportantTraceMetadata;

/** Преобразует доменную сводку трейса в ordinary или important представление API. */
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
                List.copyOf(summary.serviceNames()),
                false,
                null,
                List.of());
    }

    static TraceSummaryView important(TraceSummary summary, ImportantTraceMetadata metadata) {
        return new TraceSummaryView(
                summary.traceId().toHex(),
                summary.rootServiceName(),
                summary.rootSpanName(),
                summary.rootSpanFound(),
                summary.start(),
                Duration.between(summary.start(), summary.end()),
                summary.spanCount(),
                summary.errorCount(),
                List.copyOf(summary.serviceNames()),
                true,
                metadata.expiresAt(),
                matchedRules(metadata));
    }

    static List<MatchedRuleView> matchedRules(ImportantTraceMetadata metadata) {
        return metadata.matchedRules().stream()
                .map(rule -> new MatchedRuleView(rule.ruleId(), rule.ruleName()))
                .toList();
    }
}
