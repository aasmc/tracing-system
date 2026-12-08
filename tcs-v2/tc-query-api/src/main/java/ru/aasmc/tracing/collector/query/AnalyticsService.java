package ru.aasmc.tracing.collector.query;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsMetricType;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsWidget;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchAnalyticsRepository;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchAttributeKeyRepository;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchReadSession;
import ru.aasmc.tracing.collector.persistence.AnalyticsAggregate;
import ru.aasmc.tracing.collector.persistence.AnalyticsGroup;
import ru.aasmc.tracing.collector.persistence.AnalyticsWidgetRepository;
import ru.aasmc.tracing.collector.persistence.AnalyticsWindow;

/**
 * Вычисляет виджеты в одной PIT на attribute+span+operation: trace/operation criteria, projection membership,
 * scalar counters и group values читают один OpenSearch snapshot без JDBC analytics.
 */
@Service
class AnalyticsService {

    private static final int MAX_GROUPS = 20;
    private static final int DEFAULT_VALUE_LIMIT = 20;

    private final OpenSearchAnalyticsRepository repository;
    private final OpenSearchAttributeKeyRepository attributeKeys;
    private final AnalyticsWidgetRepository widgets;
    private final AnalyticsQueryProperties analytics;
    private final QueryProperties query;
    private final SettingsValidation validation;
    private final Clock clock;
    private final QueryTransactions transactions;
    private final OpenSearchQueryExecutor queryExecutor;

    AnalyticsService(
            OpenSearchAnalyticsRepository repository,
            OpenSearchAttributeKeyRepository attributeKeys,
            AnalyticsWidgetRepository widgets,
            AnalyticsQueryProperties analytics,
            QueryProperties query,
            SettingsValidation validation,
            Clock clock,
            QueryTransactions transactions,
            OpenSearchQueryExecutor queryExecutor) {
        this.repository = repository;
        this.attributeKeys = attributeKeys;
        this.widgets = widgets;
        this.analytics = analytics;
        this.query = query;
        this.validation = validation;
        this.clock = clock;
        this.transactions = transactions;
        this.queryExecutor = queryExecutor;
    }

    AnalyticsResponse aggregate(@Nullable String window) {
        Duration selected = window == null ? analytics.defaultWindow() : parseWindow(window);
        Instant to = clock.instant();
        Instant from = to.minus(selected);
        AnalyticsWindow actual = new AnalyticsWindow(from.minus(query.clockSkewAllowance()), from, to);
        try (OpenSearchReadSession session =
                queryExecutor.open("tc-attribute-read-v1", "tc-span-read-v1", "tc-operation-v1")) {
            return transactions.read(() -> {
                List<AnalyticsWidgetResult> results = widgets.findAll().stream()
                        .filter(AnalyticsWidget::enabled)
                        .peek(validation::validate)
                        .map(widget -> execute(widget, actual, session))
                        .toList();
                return new AnalyticsResponse(selected.toString(), from, to, to, List.of(), results);
            });
        }
    }

    List<String> attributeValues(String key, @Nullable String prefix, @Nullable Integer limit) {
        if (key.isBlank()) {
            throw new QueryViolationException(QueryErrorCode.UNKNOWN_ATTRIBUTE_KEY, "attribute key must not be blank");
        }
        validation.validateKey(key);
        int actualLimit = limit == null ? DEFAULT_VALUE_LIMIT : limit;
        if (actualLimit < 1 || actualLimit > query.maxPageSize()) {
            throw new QueryViolationException(
                    QueryErrorCode.INVALID_REQUEST_PARAMETER, "limit must be between 1 and " + query.maxPageSize());
        }
        String actualPrefix = prefix == null ? "" : prefix;
        return attributeKeys.attributeValues(key, actualPrefix, actualLimit);
    }

    private AnalyticsWidgetResult execute(
            AnalyticsWidget widget, AnalyticsWindow window, OpenSearchReadSession session) {
        if (widget.groupByKey() != null) {
            List<AnalyticsGroup> groups = widget.metricType() == AnalyticsMetricType.TRACES
                    ? repository.traceGroups(session, window, widget.criteria(), widget.groupByKey())
                    : repository.operationGroups(
                            session, window, widget.criteria(), widget.definitionName(), widget.groupByKey());
            boolean truncated = groups.size() > MAX_GROUPS;
            List<AnalyticsGroupView> page = groups.stream()
                    .limit(MAX_GROUPS)
                    .map(group -> new AnalyticsGroupView(group.value(), group.count(), group.errorCount()))
                    .toList();
            return new AnalyticsWidgetResult(
                    widget.id(),
                    widget.name(),
                    widget.metricType(),
                    widget.definitionName(),
                    widget.groupByKey(),
                    null,
                    null,
                    null,
                    page,
                    truncated);
        }
        AnalyticsAggregate aggregate = widget.metricType() == AnalyticsMetricType.TRACES
                ? repository.traces(session, window, widget.criteria())
                : repository.operations(session, window, widget.criteria(), widget.definitionName());
        return new AnalyticsWidgetResult(
                widget.id(),
                widget.name(),
                widget.metricType(),
                widget.definitionName(),
                null,
                widget.metricType() == AnalyticsMetricType.TRACES ? aggregate.count() : null,
                widget.metricType() == AnalyticsMetricType.OPERATIONS ? aggregate.count() : null,
                aggregate.errorCount(),
                List.of(),
                false);
    }

    private Duration parseWindow(String value) {
        Duration parsed;
        try {
            parsed = Duration.parse(value);
        } catch (DateTimeParseException exception) {
            throw new QueryViolationException(
                    QueryErrorCode.INVALID_ANALYTICS_WINDOW, "window is not an ISO-8601 duration: " + value, exception);
        }
        if (!parsed.isPositive()) {
            throw new QueryViolationException(
                    QueryErrorCode.INVALID_ANALYTICS_WINDOW, "analytics window must be positive");
        }
        if (parsed.compareTo(analytics.maxWindow()) > 0) {
            throw new QueryViolationException(
                    QueryErrorCode.ANALYTICS_WINDOW_TOO_LARGE, "analytics window exceeds max " + analytics.maxWindow());
        }
        return parsed;
    }
}
