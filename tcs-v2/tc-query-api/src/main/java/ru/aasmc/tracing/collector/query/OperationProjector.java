package ru.aasmc.tracing.collector.query;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import ru.aasmc.tracing.collector.domain.operation.BusinessOperation;
import ru.aasmc.tracing.collector.domain.operation.BusinessOperationDefinition;
import ru.aasmc.tracing.collector.domain.operation.Correlation;
import ru.aasmc.tracing.collector.domain.operation.DefinitionFingerprint;
import ru.aasmc.tracing.collector.domain.operation.OperationLinker;
import ru.aasmc.tracing.collector.domain.operation.WalkStart;
import ru.aasmc.tracing.collector.persistence.OperationProjectionRepository;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequest;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequestRepository;
import ru.aasmc.tracing.collector.persistence.ProjectionCheckpoint;
import ru.aasmc.tracing.collector.persistence.TraceAttributeLinks;

/**
 * Pending queue не использует received_at для исключения работы. Каждый trace обрабатывается всеми definitions, после
 * чего processed_version меняется CAS на захваченную request_version. Concurrent span upsert увеличивает версию и
 * оставляет trace pending. Initial/fingerprint rebuild повторно ставит union живых ordinary и unexpired important IDs.
 */
@Component
class OperationProjector {

    private static final String QUEUE_LOCK = "all-definitions";

    private final BusinessOperationProperties definitions;
    private final OperationProjectionRepository repository;
    private final OperationWorkRequestRepository workQueue;
    private final OperationLinker linker;
    private final OperationProjectionProperties properties;
    private final OperationProjectionMetrics metrics;
    private final Clock clock;
    private final RetentionSettings retention;
    private final TransactionTemplate transactions;

    OperationProjector(
            BusinessOperationProperties definitions,
            OperationProjectionRepository repository,
            OperationWorkRequestRepository workQueue,
            TraceAttributeLinks links,
            OperationProjectionProperties properties,
            OperationProjectionMetrics metrics,
            Clock clock,
            RetentionSettings retention,
            PlatformTransactionManager transactionManager) {
        this.definitions = definitions;
        this.repository = repository;
        this.workQueue = workQueue;
        this.linker = new OperationLinker(links, definitions.walkLimits());
        this.properties = properties;
        this.metrics = metrics;
        this.clock = clock;
        this.retention = retention;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    /** Один bounded pending batch; возвращает общее число выбранных trace IDs независимо от числа definitions. */
    int runOnce() {
        Optional<BatchResult> result = transactions.execute(status -> projectBatch());
        if (result.isEmpty()) {
            return 0;
        }
        BatchResult batch = result.orElseThrow();
        // Отдельный READ COMMITTED statement после lock wait перепроверяет свежие версии без RR serialization error.
        workQueue.deleteCompletedBefore(clock.instant().minus(retention.window()));
        batch.definitions()
                .forEach((name, definition) -> metrics.committed(
                        name,
                        definition.processed(),
                        definition.merges(),
                        lagSeconds(definition.latest(), definition.checkpoint())));
        return batch.processed();
    }

    private Optional<BatchResult> projectBatch() {
        if (!repository.tryLock(QUEUE_LOCK)) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        List<DefinitionState> definitions = this.definitions.definitions().stream()
                .map(definition -> ensureDefinition(definition.toDomain(), now))
                .toList();
        List<OperationWorkRequest> batch = workQueue.nextPending(properties.batchSize());
        Map<String, Integer> merges = new LinkedHashMap<>();
        for (DefinitionState definition : definitions) {
            merges.put(definition.definition().name(), 0);
        }
        for (OperationWorkRequest work : batch) {
            for (DefinitionState definition : definitions) {
                BusinessOperation operation = link(definition.definition(), work.traceId());
                merges.computeIfPresent(
                        definition.definition().name(),
                        (ignored, count) -> count + repository.project(operation, work.traceId(), now));
                definition.checkpoint = new ProjectionCheckpoint(
                        definition.definition().name(),
                        definition.fingerprint(),
                        work.lastRequestedAt(),
                        work.traceId(),
                        now);
            }
            workQueue.markProcessed(work);
        }
        for (DefinitionState definition : definitions) {
            repository.saveCheckpoint(definition.checkpoint);
        }
        repository.refreshImportantFlags(now);
        repository.cleanup(now, retention.window());
        Map<String, DefinitionResult> results = new LinkedHashMap<>();
        for (DefinitionState definition : definitions) {
            results.put(
                    definition.definition().name(),
                    new DefinitionResult(
                            batch.size(),
                            merges.get(definition.definition().name()),
                            definition.latest,
                            definition.checkpoint));
        }
        return Optional.of(new BatchResult(batch.size(), results));
    }

    private DefinitionState ensureDefinition(BusinessOperationDefinition definition, Instant now) {
        String fingerprint = DefinitionFingerprint.of(definition);
        Optional<ProjectionCheckpoint> current = repository.checkpoint(definition.name());
        ProjectionCheckpoint checkpoint =
                current.orElseGet(() -> new ProjectionCheckpoint(definition.name(), fingerprint, null, null, now));
        if (current.isEmpty()) {
            repository.createCheckpoint(checkpoint);
            workQueue.requeueLiveTraces(now);
        } else if (!checkpoint.fingerprint().equals(fingerprint)) {
            repository.resetProjection(definition.name(), fingerprint, now);
            checkpoint = new ProjectionCheckpoint(definition.name(), fingerprint, null, null, now);
            workQueue.requeueLiveTraces(now);
        }
        Instant latest = repository.latestReceivedAt(definition.keys()).orElse(null);
        return new DefinitionState(definition, fingerprint, checkpoint, latest);
    }

    private BusinessOperation link(
            BusinessOperationDefinition definition, ru.aasmc.tracing.collector.domain.trace.TraceId traceId) {
        BusinessOperation operation = linker.link(definition, new WalkStart.FromTrace(traceId));
        if (!operation.truncated()) {
            return operation;
        }
        Correlation start = operation.correlations().stream()
                .min(Comparator.comparing(Correlation::key).thenComparing(Correlation::value))
                .orElseThrow(() -> new IllegalStateException("truncated operation has no start value"));
        return linker.link(definition, new WalkStart.FromValue(start.keyValue()));
    }

    private static long lagSeconds(@Nullable Instant latest, ProjectionCheckpoint checkpoint) {
        if (latest == null || checkpoint.lastReceivedAt() == null) {
            return 0;
        }
        return Math.max(0, Duration.between(checkpoint.lastReceivedAt(), latest).toSeconds());
    }

    private static final class DefinitionState {
        private final BusinessOperationDefinition definition;
        private final String fingerprint;
        private ProjectionCheckpoint checkpoint;
        private final Instant latest;

        /** {@code latest = null} означает отсутствие committed ordinary строк с definition keys. */
        private DefinitionState(
                BusinessOperationDefinition definition,
                String fingerprint,
                ProjectionCheckpoint checkpoint,
                @Nullable Instant latest) {
            this.definition = definition;
            this.fingerprint = fingerprint;
            this.checkpoint = checkpoint;
            this.latest = latest;
        }

        private BusinessOperationDefinition definition() {
            return definition;
        }

        private String fingerprint() {
            return fingerprint;
        }
    }

    private record BatchResult(int processed, Map<String, DefinitionResult> definitions) {}

    private record DefinitionResult(
            int processed, int merges, @Nullable Instant latest, ProjectionCheckpoint checkpoint) {}
}
