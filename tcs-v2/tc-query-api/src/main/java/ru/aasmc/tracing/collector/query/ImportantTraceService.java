package ru.aasmc.tracing.collector.query;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.domain.trace.TraceSummary;
import ru.aasmc.tracing.collector.persistence.ImportantTraceFilter;
import ru.aasmc.tracing.collector.persistence.ImportantTraceMetadata;
import ru.aasmc.tracing.collector.persistence.ImportantTraceMetadataRepository;
import ru.aasmc.tracing.collector.persistence.ImportantTraceSearchRepository;
import ru.aasmc.tracing.collector.persistence.ImportantTraceStats;
import ru.aasmc.tracing.collector.persistence.ImportantTraceStatsFilter;
import ru.aasmc.tracing.collector.persistence.TraceSummaryRepository;

/** Important search без ordinary clamp и bounded stats по настройкам окон A2. */
@Service
class ImportantTraceService {

    private final ImportantTraceSearchRepository repository;
    private final TraceSummaryRepository summaries;
    private final ImportantTraceMetadataRepository metadata;
    private final QueryProperties query;
    private final AnalyticsQueryProperties analytics;
    private final Clock clock;
    private final QueryTransactions transactions;

    ImportantTraceService(
            ImportantTraceSearchRepository repository,
            TraceSummaryRepository summaries,
            ImportantTraceMetadataRepository metadata,
            QueryProperties query,
            AnalyticsQueryProperties analytics,
            Clock clock,
            QueryTransactions transactions) {
        this.repository = repository;
        this.summaries = summaries;
        this.metadata = metadata;
        this.query = query;
        this.analytics = analytics;
        this.clock = clock;
        this.transactions = transactions;
    }

    TraceSearchPage search(
            List<KeyValue> criteria,
            @Nullable String from,
            @Nullable String to,
            @Nullable Integer limit,
            @Nullable String cursor,
            @Nullable UUID ruleId,
            boolean errorsOnly) {
        Objects.requireNonNull(criteria, "criteria");
        List<KeyValue> distinct = List.copyOf(new LinkedHashSet<>(criteria));
        if (distinct.size() > query.maxCriteria()) {
            throw new QueryViolationException(
                    QueryErrorCode.TOO_MANY_CRITERIA,
                    distinct.size() + " criteria exceed the maximum of " + query.maxCriteria());
        }
        Instant parsedFrom = from == null ? Instant.EPOCH : parseInstant(from, "from");
        Instant parsedTo = to == null ? clock.instant() : parseInstant(to, "to");
        if (!parsedFrom.isBefore(parsedTo)) {
            throw new QueryViolationException(
                    QueryErrorCode.INVALID_TIME_RANGE, "from " + parsedFrom + " must be before to " + parsedTo);
        }
        int pageSize = limit == null ? query.defaultPageSize() : limit;
        if (pageSize < 1 || pageSize > query.maxPageSize()) {
            throw new QueryViolationException(
                    QueryErrorCode.INVALID_REQUEST_PARAMETER, "limit must be between 1 and " + query.maxPageSize());
        }
        Cursor parsedCursor = cursor == null ? null : Cursor.parse(cursor);
        return transactions.read(() -> {
            Instant now = clock.instant();
            ImportantTraceFilter filter = new ImportantTraceFilter(distinct, parsedFrom, parsedTo, ruleId, errorsOnly);
            List<TraceId> matches =
                    repository.search(filter, now, parsedCursor == null ? null : parsedCursor.traceId(), pageSize + 1);
            boolean hasNext = matches.size() > pageSize;
            List<TraceId> page = hasNext ? matches.subList(0, pageSize) : matches;
            Map<TraceId, TraceSummary> summaryById = summaries.summaries(page).stream()
                    .collect(Collectors.toMap(TraceSummary::traceId, Function.identity()));
            Map<TraceId, ImportantTraceMetadata> metadataById = metadata.unexpired(page, now);
            List<TraceSummaryView> views = page.stream()
                    .filter(summaryById::containsKey)
                    .filter(metadataById::containsKey)
                    .map(traceId -> TraceSummaryViews.important(summaryById.get(traceId), metadataById.get(traceId)))
                    .toList();
            String nextCursor = hasNext ? new Cursor(page.getLast()).encode() : null;
            return new TraceSearchPage(views, nextCursor);
        });
    }

    ImportantTraceStatsResponse stats(@Nullable String window, @Nullable UUID ruleId, boolean errorsOnly) {
        Duration parsedWindow = window == null ? analytics.importantDefaultWindow() : parseWindow(window);
        Instant to = clock.instant();
        Instant from = to.minus(parsedWindow);
        return transactions.read(() -> {
            ImportantTraceStats stats =
                    repository.stats(new ImportantTraceStatsFilter(from, to, ruleId, errorsOnly), to);
            double errorRate = stats.total() == 0 ? 0.0 : (double) stats.errors() / stats.total();
            return new ImportantTraceStatsResponse(stats.total(), stats.errors(), errorRate, from, to, to);
        });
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
                    QueryErrorCode.INVALID_ANALYTICS_WINDOW, "important stats window must be positive");
        }
        if (parsed.compareTo(analytics.importantMaxWindow()) > 0) {
            throw new QueryViolationException(
                    QueryErrorCode.ANALYTICS_WINDOW_TOO_LARGE,
                    "important stats window exceeds max " + analytics.importantMaxWindow());
        }
        return parsed;
    }

    private static Instant parseInstant(String value, String name) {
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException exception) {
            throw new QueryViolationException(
                    QueryErrorCode.INVALID_TIME_RANGE, name + " is not an ISO-8601 instant: " + value, exception);
        }
    }
}
