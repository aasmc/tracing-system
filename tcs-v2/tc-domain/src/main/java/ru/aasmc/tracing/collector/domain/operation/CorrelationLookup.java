package ru.aasmc.tracing.collector.domain.operation;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/** Finds correlation key values in the stored traces. */
public interface CorrelationLookup {

    /**
     * The traces having a span with any of the given values.
     *
     * @param values the values to look for, not empty
     * @param limit the most traces returned, positive; when more traces match, the ones with the smallest ids, so the
     *     answer is the same however the traces are stored
     */
    Set<TraceId> tracesWith(Collection<KeyValue> values, int limit);

    /**
     * The values of the given keys on the spans of the given traces, in no particular order.
     *
     * @param traces the traces, not empty
     * @param keys the keys, not empty; values of other keys are not returned
     */
    List<Correlation> valuesOf(Collection<TraceId> traces, Collection<String> keys);
}
