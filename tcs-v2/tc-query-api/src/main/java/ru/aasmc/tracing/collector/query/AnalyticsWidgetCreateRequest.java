package ru.aasmc.tracing.collector.query;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsMetricType;

/** Данные создания виджета; version, id и метки времени назначает сервер. */
public record AnalyticsWidgetCreateRequest(
        String name,
        AnalyticsMetricType metricType,
        @Nullable String definitionName,
        @Nullable String groupByKey,
        int position,
        boolean enabled,
        @Nullable List<AttributeCriterion> criteria) {

    public AnalyticsWidgetCreateRequest {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(metricType, "metricType");
        criteria = criteria == null ? List.of() : List.copyOf(criteria);
    }
}
