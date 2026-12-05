package ru.aasmc.tracing.collector.query;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsMetricType;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsWidget;

/** Сохранённый виджет с назначенной сервером версией и метками времени UTC. */
public record AnalyticsWidgetResponse(
        UUID id,
        String name,
        AnalyticsMetricType metricType,
        @Nullable String definitionName,
        @Nullable String groupByKey,
        int position,
        boolean enabled,
        long version,
        Instant createdAt,
        Instant updatedAt,
        List<AttributeCriterion> criteria) {

    public AnalyticsWidgetResponse {
        criteria = List.copyOf(criteria);
    }

    static AnalyticsWidgetResponse from(AnalyticsWidget widget) {
        return new AnalyticsWidgetResponse(
                widget.id(),
                widget.name(),
                widget.metricType(),
                widget.definitionName(),
                widget.groupByKey(),
                widget.position(),
                widget.enabled(),
                widget.version(),
                widget.createdAt(),
                widget.updatedAt(),
                widget.criteria().stream().map(AttributeCriterion::from).toList());
    }
}
