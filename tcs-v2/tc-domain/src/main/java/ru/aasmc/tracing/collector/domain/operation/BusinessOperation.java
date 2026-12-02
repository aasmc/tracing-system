package ru.aasmc.tracing.collector.domain.operation;

import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.SortedSet;
import java.util.TreeSet;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * The traces of one business operation and the correlation values that connect them.
 *
 * <p>Both collections are immutable and sorted (traces by id; correlations by trace, span start, span, key and value),
 * so two operations with the same content are equal however they were assembled.
 *
 * @param definition the kind of operation
 * @param traces the traces of the operation
 * @param correlations every value of the definition's keys on these traces
 * @param truncated whether a walk limit stopped the search, so the operation may have more traces
 */
public record BusinessOperation(
        BusinessOperationDefinition definition,
        SortedSet<TraceId> traces,
        List<Correlation> correlations,
        boolean truncated) {

    private static final Comparator<Correlation> CORRELATION_ORDER = Comparator.comparing(Correlation::traceId)
            .thenComparing(Correlation::spanStart)
            .thenComparing(Correlation::spanId)
            .thenComparing(Correlation::key)
            .thenComparing(Correlation::value);

    public BusinessOperation {
        Objects.requireNonNull(definition, "definition");
        SortedSet<TraceId> byId = new TreeSet<>(Comparator.naturalOrder());
        byId.addAll(traces);
        traces = Collections.unmodifiableSortedSet(byId);
        correlations = correlations.stream().sorted(CORRELATION_ORDER).toList();
    }

    /** The distinct values of the definition's primary key; they identify the operation to people. */
    public SortedSet<String> primaryValues() {
        SortedSet<String> values = new TreeSet<>();
        correlations.stream()
                .filter(correlation -> correlation.key().equals(definition.primaryKey()))
                .forEach(correlation -> values.add(correlation.value()));
        return Collections.unmodifiableSortedSet(values);
    }

    /** The correlations on one trace, in the order of {@link #correlations()}. */
    public List<Correlation> correlationsOf(TraceId traceId) {
        return correlations.stream()
                .filter(correlation -> correlation.traceId().equals(traceId))
                .toList();
    }

    /** Whether no value of the definition's keys was found; such an operation has no traces either. */
    public boolean isEmpty() {
        return correlations.isEmpty();
    }
}
