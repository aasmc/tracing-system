package ru.aasmc.tracing.collector.query;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import ru.aasmc.tracing.collector.domain.operation.BusinessOperation;
import ru.aasmc.tracing.collector.domain.operation.BusinessOperationDefinition;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.operation.OperationLinker;
import ru.aasmc.tracing.collector.domain.operation.WalkStart;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.domain.trace.TraceSummary;
import ru.aasmc.tracing.collector.persistence.TraceAttributeLinks;
import ru.aasmc.tracing.collector.persistence.TraceSummaryRepository;

/**
 * Реализация {@link BusinessOperationService}: обход выполняет доменный {@link OperationLinker} над портом
 * {@link TraceAttributeLinks}, сводки трейсов операции читаются одним группирующим запросом, а ключи определений
 * помечаются по закэшированному списку ключей индекса атрибутов.
 */
@Service
class BusinessOperationServiceImpl implements BusinessOperationService {

    private final BusinessOperationProperties properties;
    private final OperationLinker linker;
    private final TraceSummaryRepository summaries;
    private final AttributeKeysCache keysCache;
    private final QueryTransactions transactions;

    BusinessOperationServiceImpl(
            BusinessOperationProperties properties,
            TraceAttributeLinks links,
            TraceSummaryRepository summaries,
            AttributeKeysCache keysCache,
            QueryTransactions transactions) {
        this.properties = properties;
        this.linker = new OperationLinker(links, properties.walkLimits());
        this.summaries = summaries;
        this.keysCache = keysCache;
        this.transactions = transactions;
    }

    @Override
    public List<BusinessOperationDefinitionView> definitions() {
        Set<String> seen = Set.copyOf(keysCache.keys());
        return properties.definitions().stream()
                .map(definition -> new BusinessOperationDefinitionView(
                        definition.name(),
                        definition.toDomain().description(),
                        definition.keys().stream()
                                .map(key -> new BusinessOperationDefinitionView.Key(key, seen.contains(key)))
                                .toList()))
                .toList();
    }

    @Override
    public BusinessOperationView operation(String definition, KeyValue start) {
        Objects.requireNonNull(start, "start");
        BusinessOperationDefinition found = properties
                .definition(definition)
                .orElseThrow(() -> new QueryViolationException(
                        QueryErrorCode.UNKNOWN_DEFINITION, "no business operation definition named " + definition));
        BusinessOperation operation = transactions.read(() -> linker.link(found, new WalkStart.FromValue(start)));
        return view(operation);
    }

    @Override
    public List<BusinessOperationView> operationsOf(TraceId traceId) {
        Objects.requireNonNull(traceId, "traceId");
        return properties.operationDefinitions().stream()
                .sorted(Comparator.comparing(BusinessOperationDefinition::name))
                .map(definition -> transactions.read(() -> linker.link(definition, new WalkStart.FromTrace(traceId))))
                .filter(operation -> !operation.isEmpty())
                .map(this::view)
                .toList();
    }

    private BusinessOperationView view(BusinessOperation operation) {
        if (operation.isEmpty()) {
            return new BusinessOperationView(
                    operation.definition().name(), List.of(), null, null, false, operation.truncated(), List.of());
        }
        Map<TraceId, TraceSummary> summariesByTrace =
                transactions.read(() -> summaries.summaries(operation.traces())).stream()
                        .collect(Collectors.toMap(TraceSummary::traceId, Function.identity()));
        // сводка могла истечь между обходом и чтением — такой трейс пропускается
        List<TraceSummary> found = operation.traces().stream()
                .map(summariesByTrace::get)
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(TraceSummary::start).thenComparing(TraceSummary::traceId))
                .toList();
        List<BusinessOperationView.OperationTraceView> traces = found.stream()
                .map(summary -> new BusinessOperationView.OperationTraceView(
                        TraceSummaryViews.view(summary),
                        operation.correlationsOf(summary.traceId()).stream()
                                .map(correlation -> new BusinessOperationView.LinkingValue(
                                        correlation.key(),
                                        correlation.value(),
                                        correlation.spanId().toHex()))
                                .toList()))
                .toList();
        Instant start = found.stream()
                .map(TraceSummary::start)
                .min(Comparator.naturalOrder())
                .orElse(null);
        Instant end = found.stream()
                .map(TraceSummary::end)
                .max(Comparator.naturalOrder())
                .orElse(null);
        boolean hasErrors = found.stream().anyMatch(summary -> summary.errorCount() > 0);
        return new BusinessOperationView(
                operation.definition().name(),
                List.copyOf(operation.primaryValues()),
                start,
                end,
                hasErrors,
                operation.truncated(),
                traces);
    }
}
