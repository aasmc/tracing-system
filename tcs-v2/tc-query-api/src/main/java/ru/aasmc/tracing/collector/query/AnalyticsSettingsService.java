package ru.aasmc.tracing.collector.query;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsWidget;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.persistence.AnalyticsWidgetRepository;

/** Транзакционные настройки виджетов; изменение виджета не увеличивает revision правил ingester'а. */
@Service
class AnalyticsSettingsService {

    private final AnalyticsWidgetRepository widgets;
    private final SettingsValidation validation;
    private final Clock clock;

    AnalyticsSettingsService(AnalyticsWidgetRepository widgets, SettingsValidation validation, Clock clock) {
        this.widgets = widgets;
        this.validation = validation;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    List<AnalyticsWidgetResponse> list() {
        return widgets.findAll().stream().map(AnalyticsWidgetResponse::from).toList();
    }

    @Transactional
    AnalyticsWidgetResponse create(AnalyticsWidgetCreateRequest request) {
        Instant now = clock.instant();
        AnalyticsWidget widget = new AnalyticsWidget(
                UUID.randomUUID(),
                request.name(),
                request.metricType(),
                request.definitionName(),
                request.groupByKey(),
                request.position(),
                request.enabled(),
                1,
                now,
                now,
                criteria(request.criteria()));
        validation.validate(widget);
        widgets.insert(widget);
        return AnalyticsWidgetResponse.from(widget);
    }

    @Transactional
    AnalyticsWidgetResponse update(UUID id, AnalyticsWidgetUpdateRequest request) {
        AnalyticsWidget existing = widgets.findById(id).orElseThrow(() -> notFound(id));
        requireVersion(existing.version(), request.version());
        AnalyticsWidget widget = new AnalyticsWidget(
                id,
                request.name(),
                request.metricType(),
                request.definitionName(),
                request.groupByKey(),
                request.position(),
                request.enabled(),
                existing.version() + 1,
                existing.createdAt(),
                clock.instant(),
                criteria(request.criteria()));
        validation.validate(widget);
        if (!widgets.update(widget, request.version())) {
            throw conflict(id);
        }
        return AnalyticsWidgetResponse.from(widget);
    }

    @Transactional
    void delete(UUID id, long expectedVersion) {
        if (widgets.delete(id, expectedVersion)) {
            return;
        }
        if (widgets.findById(id).isPresent()) {
            throw conflict(id);
        }
        throw notFound(id);
    }

    private static List<KeyValue> criteria(List<AttributeCriterion> criteria) {
        return criteria.stream().map(AttributeCriterion::toDomain).toList();
    }

    private static void requireVersion(long actual, long expected) {
        if (actual != expected) {
            throw new QueryViolationException(
                    QueryErrorCode.SETTINGS_VERSION_CONFLICT,
                    "expected settings version " + expected + " but actual version is " + actual);
        }
    }

    private static QueryViolationException conflict(UUID id) {
        return new QueryViolationException(
                QueryErrorCode.SETTINGS_VERSION_CONFLICT, "analytics widget was concurrently changed: " + id);
    }

    private static QueryViolationException notFound(UUID id) {
        return new QueryViolationException(QueryErrorCode.WIDGET_NOT_FOUND, "analytics widget not found: " + id);
    }
}
