package ru.aasmc.tracing.collector.query;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Периодический projector; тесты отключают фоновый тик и вызывают bounded batch явно. */
@Component
@ConditionalOnProperty(prefix = "tcs.operation-projection", name = "enabled", matchIfMissing = true)
class OperationProjectionScheduler {

    private final OperationProjector projector;

    OperationProjectionScheduler(OperationProjector projector) {
        this.projector = projector;
    }

    @Scheduled(
            fixedDelayString = "${tcs.operation-projection.poll-interval:1s}",
            initialDelayString = "${tcs.operation-projection.poll-interval:1s}")
    void project() {
        projector.runOnce();
    }
}
