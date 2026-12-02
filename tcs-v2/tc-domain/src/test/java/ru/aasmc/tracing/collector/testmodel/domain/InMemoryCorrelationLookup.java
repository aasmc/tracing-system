package ru.aasmc.tracing.collector.testmodel.domain;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import ru.aasmc.tracing.collector.domain.operation.Correlation;
import ru.aasmc.tracing.collector.domain.operation.CorrelationLookup;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * {@link CorrelationLookup} поверх списка строк, запоминающий аргументы каждого вызова и отклоняющий аргументы,
 * которые порт не допускает.
 */
public final class InMemoryCorrelationLookup implements CorrelationLookup {

    private final List<Correlation> rows;
    private final List<Set<KeyValue>> tracesWithCalls = new ArrayList<>();
    private final List<Set<TraceId>> valuesOfCalls = new ArrayList<>();

    /** Отвечает в порядке {@code rows}. */
    public InMemoryCorrelationLookup(List<Correlation> rows) {
        this.rows = List.copyOf(rows);
    }

    /** Отвечает в порядке {@code rows}, выбранном сидом {@code seed}. */
    public static InMemoryCorrelationLookup shuffled(List<Correlation> rows, long seed) {
        List<Correlation> copy = new ArrayList<>(rows);
        Collections.shuffle(copy, new Random(seed));
        return new InMemoryCorrelationLookup(copy);
    }

    @Override
    public Set<TraceId> tracesWith(Collection<KeyValue> values, int limit) {
        require(!values.isEmpty() && limit >= 1, "tracesWith needs values and a positive limit");
        tracesWithCalls.add(Set.copyOf(values));
        Set<TraceId> matching = new LinkedHashSet<>();
        for (Correlation row : rows) {
            if (values.contains(row.keyValue())) {
                matching.add(row.traceId());
            }
        }
        Set<TraceId> smallest = new TreeSet<>(matching).stream().limit(limit).collect(Collectors.toSet());
        Set<TraceId> inRowOrder = new LinkedHashSet<>(matching);
        inRowOrder.retainAll(smallest);
        return inRowOrder;
    }

    @Override
    public List<Correlation> valuesOf(Collection<TraceId> traces, Collection<String> keys) {
        require(!traces.isEmpty() && !keys.isEmpty(), "valuesOf needs traces and keys");
        valuesOfCalls.add(Set.copyOf(traces));
        return rows.stream()
                .filter(row -> traces.contains(row.traceId()) && keys.contains(row.key()))
                .toList();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }

    /** Значения каждого вызова {@link #tracesWith}, в порядке вызовов. */
    public List<Set<KeyValue>> tracesWithCalls() {
        return tracesWithCalls;
    }

    /** Трейсы каждого вызова {@link #valuesOf}, в порядке вызовов. */
    public List<Set<TraceId>> valuesOfCalls() {
        return valuesOfCalls;
    }
}
