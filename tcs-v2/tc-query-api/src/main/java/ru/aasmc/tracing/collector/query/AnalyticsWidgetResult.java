package ru.aasmc.tracing.collector.query;

import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsMetricType;

/** Результат виджета: у scalar заполнен соответствующий count, у grouped — groups; неприменимые поля NULL. */
public record AnalyticsWidgetResult(
        UUID id,
        String name,
        AnalyticsMetricType metricType,
        @Nullable String definitionName,
        @Nullable String groupByKey,
        @Nullable Long traceCount,
        @Nullable Long operationCount,
        @Nullable Long errorCount,
        List<AnalyticsGroupView> groups,
        boolean groupsTruncated) {

    public AnalyticsWidgetResult {
        groups = List.copyOf(groups);
    }
}
