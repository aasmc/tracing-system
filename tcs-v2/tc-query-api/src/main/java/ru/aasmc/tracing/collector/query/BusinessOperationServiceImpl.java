package ru.aasmc.tracing.collector.query;

import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import ru.aasmc.tracing.collector.domain.operation.BusinessOperationDefinition;
import ru.aasmc.tracing.collector.domain.operation.Correlation;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.domain.trace.TraceSummary;
import ru.aasmc.tracing.collector.persistence.ImportantTraceMetadata;
import ru.aasmc.tracing.collector.persistence.ImportantTraceMetadataRepository;
import ru.aasmc.tracing.collector.persistence.OperationProjectionRepository;
import ru.aasmc.tracing.collector.persistence.ProjectionCheckpoint;
import ru.aasmc.tracing.collector.persistence.StoredOperation;
import ru.aasmc.tracing.collector.persistence.TraceAttributeLinks;
import ru.aasmc.tracing.collector.persistence.TraceSummaryRepository;

/**
 * Читает сохранённую проекцию без обхода графа. Current summaries маршрутизируются между ordinary/important;
 * отсутствующие expired members пропускаются, а наличие таких записей отражается в partial. Linking values — один
 * плоский valuesOf для доступных members, не OperationLinker и не повторный поиск операции.
 */
@Service
class BusinessOperationServiceImpl implements BusinessOperationService {

    private final BusinessOperationProperties properties;
    private final OperationProjectionRepository projection;
    private final TraceSummaryRepository summaries;
    private final TraceAttributeLinks links;
    private final AttributeKeysCache keysCache;
    private final QueryTransactions transactions;
    private final ImportantTraceMetadataRepository importantMetadata;
    private final Clock clock;

    BusinessOperationServiceImpl(
            BusinessOperationProperties properties,
            OperationProjectionRepository projection,
            TraceSummaryRepository summaries,
            TraceAttributeLinks links,
            AttributeKeysCache keysCache,
            QueryTransactions transactions,
            ImportantTraceMetadataRepository importantMetadata,
            Clock clock) {
        this.properties = properties;
        this.projection = projection;
        this.summaries = summaries;
        this.links = links;
        this.keysCache = keysCache;
        this.transactions = transactions;
        this.importantMetadata = importantMetadata;
        this.clock = clock;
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
        var found = properties
                .definition(definition)
                .orElseThrow(() -> new QueryViolationException(
                        QueryErrorCode.UNKNOWN_DEFINITION, "no business operation definition named " + definition));
        if (!found.hasKey(start.key())) {
            throw new ru.aasmc.tracing.collector.domain.DomainViolationException(
                    ru.aasmc.tracing.collector.domain.ViolationCode.KEY_NOT_IN_DEFINITION,
                    start.key() + " is not a key of " + definition);
        }
        return transactions.read(() -> {
            Instant dataAsOf = dataAsOf(definition);
            return projection
                    .findByCorrelation(definition, start)
                    .map(operation -> view(operation, found, dataAsOf))
                    .orElseGet(() -> empty(definition, dataAsOf));
        });
    }

    @Override
    public List<BusinessOperationView> operationsOf(TraceId traceId) {
        Objects.requireNonNull(traceId, "traceId");
        return transactions.read(() -> properties.operationDefinitions().stream()
                .sorted(Comparator.comparing(BusinessOperationDefinition::name))
                .flatMap(definition -> projection.findByTrace(traceId).stream()
                        .filter(operation -> operation.definitionName().equals(definition.name()))
                        .map(operation -> view(operation, definition, dataAsOf(definition.name()))))
                .filter(view -> !view.traces().isEmpty())
                .toList());
    }

    private BusinessOperationView view(
            StoredOperation operation, BusinessOperationDefinition definition, @Nullable Instant dataAsOf) {
        List<TraceSummary> found = summaries.summaries(operation.memberIds()).stream()
                .sorted(Comparator.comparing(TraceSummary::start).thenComparing(TraceSummary::traceId))
                .toList();
        if (found.isEmpty()) {
            return empty(definition.name(), dataAsOf);
        }
        Map<TraceId, TraceSummary> byId =
                found.stream().collect(Collectors.toMap(TraceSummary::traceId, Function.identity()));
        Map<TraceId, ImportantTraceMetadata> important = importantMetadata.unexpired(byId.keySet(), clock.instant());
        List<Correlation> correlations = links.valuesOf(byId.keySet(), definition.keys());
        List<BusinessOperationView.OperationTraceView> traces = found.stream()
                .map(summary -> new BusinessOperationView.OperationTraceView(
                        summaryView(summary, important.get(summary.traceId())),
                        correlationsOf(summary.traceId(), correlations)))
                .toList();
        return new BusinessOperationView(
                operation.definitionName(),
                operation.primaryValues(),
                operation.startedAt(),
                operation.endedAt(),
                operation.hasErrors(),
                operation.truncated(),
                traces,
                found.size() < operation.memberIds().size(),
                !important.isEmpty(),
                dataAsOf);
    }

    private static TraceSummaryView summaryView(TraceSummary summary, @Nullable ImportantTraceMetadata metadata) {
        return metadata == null ? TraceSummaryViews.view(summary) : TraceSummaryViews.important(summary, metadata);
    }

    private static List<BusinessOperationView.LinkingValue> correlationsOf(
            TraceId traceId, List<Correlation> correlations) {
        return correlations.stream()
                .filter(correlation -> correlation.traceId().equals(traceId))
                .sorted(Comparator.comparing(Correlation::spanStart)
                        .thenComparing(Correlation::spanId)
                        .thenComparing(Correlation::key)
                        .thenComparing(Correlation::value))
                .map(correlation -> new BusinessOperationView.LinkingValue(
                        correlation.key(),
                        correlation.value(),
                        correlation.spanId().toHex()))
                .toList();
    }

    private static BusinessOperationView empty(String definition, @Nullable Instant dataAsOf) {
        return new BusinessOperationView(
                definition, List.of(), null, null, false, false, List.of(), false, false, dataAsOf);
    }

    private Instant dataAsOf(String definition) {
        return projection
                .checkpoint(definition)
                .map(ProjectionCheckpoint::projectedAt)
                .orElse(null);
    }
}
