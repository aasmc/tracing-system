package ru.aasmc.tracing.collector.query;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsMetricType;

/** Полная замена виджета с явной ожидаемой версией для optimistic locking. */
public record AnalyticsWidgetUpdateRequest(
        String name,
        AnalyticsMetricType metricType,
        @Nullable String definitionName,
        @Nullable String groupByKey,
        int position,
        boolean enabled,
        long version,
        @Nullable List<AttributeCriterion> criteria) {

    public AnalyticsWidgetUpdateRequest {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(metricType, "metricType");
        criteria = criteria == null ? List.of() : List.copyOf(criteria);
    }
}
