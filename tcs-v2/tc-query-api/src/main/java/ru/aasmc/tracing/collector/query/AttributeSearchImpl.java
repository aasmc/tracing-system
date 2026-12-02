package ru.aasmc.tracing.collector.query;

import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.domain.trace.TraceSummary;
import ru.aasmc.tracing.collector.persistence.AttributeSearchRepository;
import ru.aasmc.tracing.collector.persistence.AttributeSearchRepository.TraceMatch;
import ru.aasmc.tracing.collector.persistence.TraceSummaryRepository;

/**
 * Реализация {@link AttributeSearch}: разбор критериев с обрезанием по окну хранения и предупреждениями, поиск
 * страницами через {@link AttributeSearchRepository} (запрашивается на одну строку больше страницы, чтобы
 * узнать о следующей) и сводки страницы одним группирующим запросом.
 */
@Service
class AttributeSearchImpl implements AttributeSearch {

    private final AttributeSearchRepository searchRepository;
    private final TraceSummaryRepository summaryRepository;
    private final AttributeKeysCache keysCache;
    private final QueryProperties properties;
    private final RetentionSettings retention;
    private final Clock clock;
    private final QueryTransactions transactions;

    AttributeSearchImpl(
            AttributeSearchRepository searchRepository,
            TraceSummaryRepository summaryRepository,
            AttributeKeysCache keysCache,
            QueryProperties properties,
            RetentionSettings retention,
            Clock clock,
            QueryTransactions transactions) {
        this.searchRepository = searchRepository;
        this.summaryRepository = summaryRepository;
        this.keysCache = keysCache;
        this.properties = properties;
        this.retention = retention;
        this.clock = clock;
        this.transactions = transactions;
    }

    @Override
    public SearchCriteria parseCriteria(
            List<KeyValue> criteria,
            @Nullable String from,
            @Nullable String to,
            @Nullable Integer limit,
            @Nullable String cursor) {
        Objects.requireNonNull(criteria, "criteria");
        List<KeyValue> distinct = List.copyOf(new LinkedHashSet<>(criteria));
        if (distinct.isEmpty()) {
            throw new QueryViolationException(
                    QueryErrorCode.NO_CRITERIA, "at least one attr.<key>=<value> criterion is required");
        }
        if (distinct.size() > properties.maxCriteria()) {
            throw new QueryViolationException(
                    QueryErrorCode.TOO_MANY_CRITERIA,
                    distinct.size() + " criteria exceed the maximum of " + properties.maxCriteria());
        }
        Instant now = clock.instant();
        Instant windowStart = now.minus(retention.window());
        List<String> warnings = new ArrayList<>();
        Instant parsedFrom = from == null ? null : parseInstant(from, "from");
        Instant parsedTo = to == null ? null : parseInstant(to, "to");
        // перевёрнутым считается только диапазон, который клиент прислал сам; границы по умолчанию не в счёт
        if (parsedFrom != null && parsedTo != null && !parsedFrom.isBefore(parsedTo)) {
            throw new QueryViolationException(
                    QueryErrorCode.INVALID_TIME_RANGE, "from " + parsedFrom + " is not before to " + parsedTo);
        }
        Instant fromInstant = parsedFrom == null ? windowStart : parsedFrom;
        Instant toInstant = parsedTo == null ? now : parsedTo;
        if (fromInstant.isBefore(windowStart)) {
            fromInstant = windowStart;
            warnings.add("from clamped to the retention window start " + windowStart);
        }
        if (!fromInstant.isBefore(toInstant)) {
            // диапазон целиком раньше окна хранения: заведомо пустая выдача, а не ошибка клиента
            fromInstant = toInstant;
        }
        int pageSize = pageSize(limit, warnings);
        Cursor parsedCursor = cursor == null ? null : Cursor.parse(cursor);
        return new SearchCriteria(distinct, fromInstant, toInstant, pageSize, parsedCursor, warnings);
    }

    @Override
    public TraceSearchPage search(SearchCriteria criteria) {
        Objects.requireNonNull(criteria, "criteria");
        if (!criteria.from().isBefore(criteria.to())) {
            // заведомо пустой диапазон, например целиком раньше окна хранения: базу не спрашиваем
            return new TraceSearchPage(List.of(), null);
        }
        // спан принят не раньше, чем начался, с точностью до расхождения часов продюсера и брокера
        Instant receivedFrom = criteria.from().minus(properties.clockSkewAllowance());
        // запрашивается на одну строку больше страницы, чтобы отличить последнюю страницу от промежуточной
        int fetchLimit = criteria.limit() + 1;
        return transactions.read(() -> {
            List<TraceMatch> matches = criteria.cursor() == null
                    ? searchRepository.matchingTraces(
                            criteria.criteria(), receivedFrom, criteria.from(), criteria.to(), fetchLimit)
                    : searchRepository.matchingTraces(
                            criteria.criteria(),
                            receivedFrom,
                            criteria.from(),
                            criteria.to(),
                            new AttributeSearchRepository.SearchCursor(
                                    criteria.cursor().matchedAt(),
                                    criteria.cursor().traceId()),
                            fetchLimit);
            boolean hasNext = matches.size() > criteria.limit();
            List<TraceMatch> page = hasNext ? matches.subList(0, criteria.limit()) : matches;
            Map<TraceId, TraceSummary> summaries =
                    summaryRepository
                            .summaries(page.stream().map(TraceMatch::traceId).toList())
                            .stream()
                            .collect(Collectors.toMap(TraceSummary::traceId, Function.identity()));
            // трейс, чьи спаны успели истечь между поиском и чтением сводок, пропускается
            List<TraceSummaryView> traces = page.stream()
                    .map(match -> summaries.get(match.traceId()))
                    .filter(Objects::nonNull)
                    .map(TraceSummaryViews::view)
                    .toList();
            String nextCursor = hasNext
                    ? new Cursor(page.getLast().matchedAt(), page.getLast().traceId()).encode()
                    : null;
            return new TraceSearchPage(traces, nextCursor);
        });
    }

    @Override
    public List<String> attributeKeys() {
        return keysCache.keys();
    }

    private static Instant parseInstant(String value, String name) {
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException exception) {
            throw new QueryViolationException(
                    QueryErrorCode.INVALID_TIME_RANGE, name + " is not an ISO-8601 instant: " + value);
        }
    }

    private int pageSize(@Nullable Integer limit, List<String> warnings) {
        if (limit == null) {
            return properties.defaultPageSize();
        }
        if (limit < 1) {
            warnings.add("limit clamped to 1");
            return 1;
        }
        if (limit > properties.maxPageSize()) {
            warnings.add("limit clamped to the maximum page size " + properties.maxPageSize());
            return properties.maxPageSize();
        }
        return limit;
    }
}
