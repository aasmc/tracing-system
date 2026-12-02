package ru.aasmc.tracing.collector.domain.operation;

import java.util.Objects;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/** Where the search for the traces of a business operation starts. */
public sealed interface WalkStart {

    /** From a trace: the operation is the one this trace belongs to. */
    record FromTrace(TraceId traceId) implements WalkStart {

        public FromTrace {
            Objects.requireNonNull(traceId, "traceId");
        }
    }

    /** From a value of one of the definition's keys, e.g. a login session id. */
    record FromValue(KeyValue value) implements WalkStart {

        public FromValue {
            Objects.requireNonNull(value, "value");
        }
    }
}
