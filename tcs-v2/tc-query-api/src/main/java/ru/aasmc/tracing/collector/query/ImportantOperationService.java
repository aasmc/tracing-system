package ru.aasmc.tracing.collector.query;

import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.domain.trace.TraceSummary;
import ru.aasmc.tracing.collector.persistence.ImportantOperationFilter;
import ru.aasmc.tracing.collector.persistence.ImportantOperationPosition;
import ru.aasmc.tracing.collector.persistence.ImportantOperationRepository;
import ru.aasmc.tracing.collector.persistence.StoredOperation;
import ru.aasmc.tracing.collector.persistence.TraceSummaryRepository;

/** Страницы important operations читают проекцию и один routed batch summaries, без OperationLinker. */
@Service
class ImportantOperationService {

    private final ImportantOperationRepository repository;
    private final TraceSummaryRepository summaries;
    private final BusinessOperationProperties definitions;
    private final QueryProperties query;
    private final Clock clock;
    private final QueryTransactions transactions;

    ImportantOperationService(
            ImportantOperationRepository repository,
            TraceSummaryRepository summaries,
            BusinessOperationProperties definitions,
            QueryProperties query,
            Clock clock,
            QueryTransactions transactions) {
        this.repository = repository;
        this.summaries = summaries;
        this.definitions = definitions;
        this.query = query;
        this.clock = clock;
        this.transactions = transactions;
    }

    ImportantOperationPage search(
            @Nullable String definition,
            boolean errorsOnly,
            @Nullable String from,
            @Nullable String to,
            @Nullable Integer limit,
            @Nullable String cursor) {
        if (definition != null && definitions.definition(definition).isEmpty()) {
            throw new QueryViolationException(
                    QueryErrorCode.UNKNOWN_OPERATION_DEFINITION,
                    "no business operation definition named " + definition);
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
        OperationCursor parsedCursor = cursor == null ? null : OperationCursor.parse(cursor);
        ImportantOperationFilter filter = new ImportantOperationFilter(definition, parsedFrom, parsedTo, errorsOnly);
        return transactions.read(() -> page(filter, clock.instant(), parsedCursor, pageSize));
    }

    private ImportantOperationPage page(
            ImportantOperationFilter filter, Instant now, @Nullable OperationCursor cursor, int pageSize) {
        List<StoredOperation> found = cursor == null
                ? repository.search(filter, now, pageSize + 1)
                : repository.search(filter, now, cursor.position(), pageSize + 1);
        boolean hasNext = found.size() > pageSize;
        List<StoredOperation> page = hasNext ? found.subList(0, pageSize) : found;
        List<TraceId> memberIds = page.stream()
                .flatMap(operation -> operation.memberIds().stream())
                .distinct()
                .toList();
        Map<TraceId, TraceSummary> summaryById = summaries.summaries(memberIds).stream()
                .collect(Collectors.toMap(TraceSummary::traceId, Function.identity()));
        List<ImportantOperationView> operations =
                page.stream().map(operation -> view(operation, summaryById)).toList();
        String nextCursor = hasNext
                ? new OperationCursor(new ImportantOperationPosition(
                                page.getLast().startedAt(), page.getLast().id()))
                        .encode()
                : null;
        return new ImportantOperationPage(operations, nextCursor);
    }

    private static ImportantOperationView view(StoredOperation operation, Map<TraceId, TraceSummary> summaryById) {
        List<TraceSummary> available = operation.memberIds().stream()
                .map(summaryById::get)
                .filter(java.util.Objects::nonNull)
                .toList();
        int errorTraceCount = (int)
                available.stream().filter(summary -> summary.errorCount() > 0).count();
        return new ImportantOperationView(
                operation.id(),
                operation.definitionName(),
                operation.primaryValues(),
                operation.startedAt(),
                operation.endedAt(),
                operation.hasErrors(),
                errorTraceCount,
                available.size(),
                true,
                available.size() < operation.memberIds().size(),
                operation.truncated());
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
