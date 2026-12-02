package ru.aasmc.tracing.collector.domain.operation;

import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.SortedSet;
import java.util.TreeSet;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * Трейсы одной бизнес-операции и значения корреляции, связывающие их.
 *
 * <p>Обе коллекции неизменяемы и отсортированы (трейсы по идентификатору; корреляции по трейсу, началу спана,
 * спану, ключу и значению), поэтому две операции с одинаковым содержимым равны независимо от того, как они были
 * собраны.
 *
 * @param definition вид операции
 * @param traces трейсы операции
 * @param correlations каждое значение ключей определения на этих трейсах
 * @param truncated остановил ли поиск лимит обхода, так что операция может иметь больше трейсов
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

    /** Различные значения первичного ключа определения; они идентифицируют операцию для людей. */
    public SortedSet<String> primaryValues() {
        SortedSet<String> values = new TreeSet<>();
        correlations.stream()
                .filter(correlation -> correlation.key().equals(definition.primaryKey()))
                .forEach(correlation -> values.add(correlation.value()));
        return Collections.unmodifiableSortedSet(values);
    }

    /** Корреляции одного трейса, в порядке {@link #correlations()}. */
    public List<Correlation> correlationsOf(TraceId traceId) {
        return correlations.stream()
                .filter(correlation -> correlation.traceId().equals(traceId))
                .toList();
    }

    /** Не найдено ли ни одного значения ключей определения; такая операция не имеет и трейсов. */
    public boolean isEmpty() {
        return correlations.isEmpty();
    }
}
