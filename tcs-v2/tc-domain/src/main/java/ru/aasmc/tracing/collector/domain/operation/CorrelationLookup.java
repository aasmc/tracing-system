package ru.aasmc.tracing.collector.domain.operation;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/** Находит значения ключей корреляции в сохранённых трейсах. */
public interface CorrelationLookup {

    /**
     * Трейсы, имеющие спан хотя бы с одним из заданных значений.
     *
     * @param values искомые значения, не пустые
     * @param limit максимальное число возвращаемых трейсов, положительное; когда совпадает больше трейсов,
     *     возвращаются трейсы с наименьшими идентификаторами, поэтому ответ одинаков при любом порядке хранения
     *     трейсов
     */
    Set<TraceId> tracesWith(Collection<KeyValue> values, int limit);

    /**
     * Значения заданных ключей на спанах заданных трейсов, в произвольном порядке.
     *
     * @param traces трейсы, не пустые
     * @param keys ключи, не пустые; значения других ключей не возвращаются
     */
    List<Correlation> valuesOf(Collection<TraceId> traces, Collection<String> keys);
}
