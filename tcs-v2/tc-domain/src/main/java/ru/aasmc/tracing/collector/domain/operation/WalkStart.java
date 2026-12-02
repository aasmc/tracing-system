package ru.aasmc.tracing.collector.domain.operation;

import java.util.Objects;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/** Точка старта поиска трейсов бизнес-операции. */
public sealed interface WalkStart {

    /** От трейса: операция — та, которой принадлежит этот трейс. */
    record FromTrace(TraceId traceId) implements WalkStart {

        public FromTrace {
            Objects.requireNonNull(traceId, "traceId");
        }
    }

    /** От значения одного из ключей определения, например идентификатора сессии входа. */
    record FromValue(KeyValue value) implements WalkStart {

        public FromValue {
            Objects.requireNonNull(value, "value");
        }
    }
}
