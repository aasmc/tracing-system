package ru.aasmc.tracing.collector.query;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/** Метрики обновляются только после коммита соответствующего batch, не во время транзакции. */
@Component
class OperationProjectionMetrics {

    private final MeterRegistry registry;
    private final ConcurrentMap<String, AtomicLong> lag = new ConcurrentHashMap<>();

    OperationProjectionMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    void committed(String definition, int traces, int merges, long lagSeconds) {
        Counter.builder("tcs.operation.projection.traces")
                .tag("definition", definition)
                .register(registry)
                .increment(traces);
        Counter.builder("tcs.operation.projection.merges")
                .tag("definition", definition)
                .register(registry)
                .increment(merges);
        lag.computeIfAbsent(definition, key -> {
                    AtomicLong value = new AtomicLong();
                    Gauge.builder("tcs.operation.projection.lag.seconds", value, AtomicLong::get)
                            .tag("definition", key)
                            .register(registry);
                    return value;
                })
                .set(lagSeconds);
    }
}
