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
 * Находит трейсы бизнес-операции, обходя общие значения корреляции в ширину. Каждый раунд ищет трейсы, имеющие
 * значения, найденные в предыдущем раунде, затем значения на этих трейсах, пока очередной раунд не перестанет
 * находить что-то новое.
 *
 * <p>Следуются только ключи определения, поэтому два определения никогда не смешиваются, даже если разделяют ключ.
 * Каждый раунд спрашивает у поиска только о значениях и трейсах, которые ещё не видел, поэтому циклы завершаются.
 * Старт от трейса сначала читает значения этого трейса, что не считается раундом, поэтому одна и та же операция
 * требует одинакового числа раундов от любой точки старта.
 *
 * <p>Поиск останавливается досрочно, с выставленным {@code truncated}, когда он превысил бы
 * {@link WalkLimits#maxTraces()} трейсов (тогда оставляются новые трейсы с наименьшими идентификаторами) или когда
 * после {@link WalkLimits#maxRounds()} раундов ещё остались новые значения для обхода. Так как поиск возвращает тоже
 * наименьшие подходящие идентификаторы, результат никогда не зависит от порядка сохранения трейсов или возврата
 * строк.
 */
public final class OperationLinker {

    private final CorrelationLookup lookup;
    private final WalkLimits limits;

    public OperationLinker(CorrelationLookup lookup, WalkLimits limits) {
        this.lookup = Objects.requireNonNull(lookup, "lookup");
        this.limits = Objects.requireNonNull(limits, "limits");
    }

    /**
     * Операция {@code definition}, которой принадлежит {@code start}. Старт, для которого на сохранённых трейсах нет
     * ни одного значения ключей определения, даёт {@linkplain BusinessOperation#isEmpty() пустую} операцию.
     *
     * @throws ru.aasmc.tracing.collector.domain.DomainViolationException {@code KEY_NOT_IN_DEFINITION}, если ключ
     *     стартового значения не входит в ключи определения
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

    /** Добавляет {@code found} в {@code correlations} и возвращает значения, которые ещё не были известны, теперь известными. */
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

    /** {@code count} наименьших из {@code traces}. */
    private static Set<TraceId> smallest(Set<TraceId> traces, int count) {
        return new HashSet<>(new TreeSet<>(traces).stream().limit(count).toList());
    }
}
