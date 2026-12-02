package ru.aasmc.tracing.collector.domain.operation;

import static ru.aasmc.tracing.collector.domain.DomainViolationException.require;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import ru.aasmc.tracing.collector.domain.ViolationCode;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * Finds the traces of a business operation by following shared correlation values, breadth first. Each round looks up
 * the traces having the values found last, then the values on those traces, until a round finds nothing new.
 *
 * <p>Only the definition's keys are followed, so two definitions never mix even when they share a key. Each round asks
 * the lookup only about values and traces it has not seen, so cycles end. Starting from a trace first reads that
 * trace's values, which is not counted as a round, so the same operation needs the same rounds from any start.
 *
 * <p>The search stops early, with {@code truncated} set, when it would exceed {@link WalkLimits#maxTraces()} traces
 * (it then keeps the new traces with the smallest ids) or when {@link WalkLimits#maxRounds()} rounds still left new
 * values to follow. As the lookup returns the smallest matching ids too, the result never depends on the order in
 * which traces were stored or rows are returned.
 */
public final class OperationLinker {

    private final CorrelationLookup lookup;
    private final WalkLimits limits;

    public OperationLinker(CorrelationLookup lookup, WalkLimits limits) {
        this.lookup = Objects.requireNonNull(lookup, "lookup");
        this.limits = Objects.requireNonNull(limits, "limits");
    }

    /**
     * The operation of {@code definition} that {@code start} belongs to. A start without any value of the definition's
     * keys on a stored trace gives an {@linkplain BusinessOperation#isEmpty() empty} operation.
     *
     * @throws ru.aasmc.tracing.collector.domain.DomainViolationException {@code KEY_NOT_IN_DEFINITION} if a starting
     *     value's key is not one of the definition's keys
     */
    public BusinessOperation link(BusinessOperationDefinition definition, WalkStart start) {
        Objects.requireNonNull(definition, "definition");
        Objects.requireNonNull(start, "start");
        Set<TraceId> knownTraces = new HashSet<>();
        Set<KeyValue> knownValues = new HashSet<>();
        List<Correlation> correlations = new ArrayList<>();
        Set<KeyValue> newValues = switch (start) {
            case WalkStart.FromTrace(TraceId traceId) -> {
                List<Correlation> found = lookup.valuesOf(Set.of(traceId), definition.keys());
                if (!found.isEmpty()) {
                    knownTraces.add(traceId);
                }
                yield remember(found, knownValues, correlations);
            }
            case WalkStart.FromValue(KeyValue value) -> {
                require(
                        definition.hasKey(value.key()),
                        ViolationCode.KEY_NOT_IN_DEFINITION,
                        value.key() + " is not a key of " + definition.name());
                knownValues.add(value);
                yield Set.of(value);
            }
        };
        for (int round = 1; round <= limits.maxRounds() && !newValues.isEmpty(); round++) {
            Set<TraceId> newTraces = new HashSet<>(lookup.tracesWith(newValues, limits.maxTraces() + 1));
            newTraces.removeAll(knownTraces);
            boolean overLimit = knownTraces.size() + newTraces.size() > limits.maxTraces();
            if (overLimit) {
                newTraces = smallest(newTraces, limits.maxTraces() - knownTraces.size());
            }
            if (newTraces.isEmpty()) {
                return new BusinessOperation(definition, new TreeSet<>(knownTraces), correlations, overLimit);
            }
            knownTraces.addAll(newTraces);
            newValues = remember(lookup.valuesOf(newTraces, definition.keys()), knownValues, correlations);
            if (overLimit) {
                return new BusinessOperation(definition, new TreeSet<>(knownTraces), correlations, true);
            }
        }
        return new BusinessOperation(definition, new TreeSet<>(knownTraces), correlations, !newValues.isEmpty());
    }

    /** Adds {@code found} to {@code correlations} and returns its values that were not known yet, now known. */
    private static Set<KeyValue> remember(
            List<Correlation> found, Set<KeyValue> knownValues, List<Correlation> correlations) {
        correlations.addAll(found);
        Set<KeyValue> newValues = new HashSet<>();
        for (Correlation correlation : found) {
            if (knownValues.add(correlation.keyValue())) {
                newValues.add(correlation.keyValue());
            }
        }
        return newValues;
    }

    /** The {@code count} smallest of {@code traces}. */
    private static Set<TraceId> smallest(Set<TraceId> traces, int count) {
        return new HashSet<>(new TreeSet<>(traces).stream().limit(count).toList());
    }
}
