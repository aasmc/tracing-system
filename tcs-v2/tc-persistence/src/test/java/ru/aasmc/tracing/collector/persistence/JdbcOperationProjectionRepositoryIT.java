package ru.aasmc.tracing.collector.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import ru.aasmc.tracing.collector.domain.operation.BusinessOperation;
import ru.aasmc.tracing.collector.domain.operation.BusinessOperationDefinition;
import ru.aasmc.tracing.collector.domain.operation.Correlation;
import ru.aasmc.tracing.collector.domain.operation.DefinitionFingerprint;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder;
import ru.aasmc.tracing.testinfra.TestIds;
import ru.aasmc.tracing.testinfra.TestRoles;

@PersistenceIT
class JdbcOperationProjectionRepositoryIT {

    private static final Instant DAY = Instant.parse("2036-01-01T00:00:00Z");
    private static final Instant NOW = DAY.plus(Duration.ofHours(1));
    private static final Instant RECEIVED = DAY.plus(Duration.ofMinutes(5));
    private static final Instant EXPIRES = NOW.plus(Duration.ofDays(1));

    private final OperationProjectionRepository repository;
    private final OperationWorkRequestRepository workRequests;
    private final SpanBatchWriter spans;
    private final ImportantTraceWriter importantWriter;
    private final PartitionRepository partitions;
    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final PlatformTransactionManager transactionManager;
    private final String definitionName = TestIds.name("projection");
    private final BusinessOperationDefinition definition =
            new BusinessOperationDefinition(definitionName, "Projection test", List.of("session_id"));
    private final List<TraceId> seeded = new ArrayList<>();

    JdbcOperationProjectionRepositoryIT(
            OperationProjectionRepository repository,
            OperationWorkRequestRepository workRequests,
            SpanBatchWriter spans,
            ImportantTraceWriter importantWriter,
            PartitionRepository partitions,
            NamedParameterJdbcTemplate jdbc,
            PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.workRequests = workRequests;
        this.spans = spans;
        this.importantWriter = importantWriter;
        this.partitions = partitions;
        this.jdbc = jdbc;
        this.transactionManager = transactionManager;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    @BeforeEach
    void setUp() {
        cleanUp();
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(3)), Duration.ofMinutes(10));
        TestRoles.asQuery();
    }

    @AfterEach
    void tearDown() {
        cleanUp();
    }

    @Test
    @DisplayName("late bridge сливает в наименьший UUID, сохраняет оба primary values и не дублирует replay")
    void lateBridgeMergeIsDeterministicAndReplaySafe() {
        TraceId first = TraceId.fromUuid(UUID.randomUUID());
        TraceId second = TraceId.fromUuid(UUID.randomUUID());
        Correlation firstCorrelation = seedSuccessful(first, "session-a", DAY);
        Correlation secondCorrelation = seedSuccessful(second, "session-b", DAY.plusSeconds(1));
        repository.project(operation(List.of(first), List.of(firstCorrelation), false), first, NOW);
        repository.project(operation(List.of(second), List.of(secondCorrelation), false), second, NOW);
        UUID firstId = repository
                .findByCorrelation(definitionName, firstCorrelation.keyValue())
                .orElseThrow()
                .id();
        UUID secondId = repository
                .findByCorrelation(definitionName, secondCorrelation.keyValue())
                .orElseThrow()
                .id();

        Correlation bridgeCorrelation = seedSuccessful(first, "session-b", DAY.plusSeconds(2));
        BusinessOperation merged = operation(
                List.of(first, second), List.of(firstCorrelation, secondCorrelation, bridgeCorrelation), true);
        assertThat(repository.project(merged, first, NOW.plusSeconds(2))).isOne();

        StoredOperation stored = repository
                .findByCorrelation(definitionName, firstCorrelation.keyValue())
                .orElseThrow();
        assertThat(stored.id()).isEqualTo(firstId.compareTo(secondId) < 0 ? firstId : secondId);
        assertThat(stored.memberIds()).containsExactlyInAnyOrder(first, second);
        assertThat(stored.primaryValues()).containsExactly("session-a", "session-b");
        assertThat(stored.truncated()).isTrue();
        assertThat(stored.startedAt()).isEqualTo(DAY);
        assertThat(stored.endedAt()).isEqualTo(DAY.plusSeconds(2).plusMillis(1));
        assertThat(repository.findByTrace(first)).containsExactly(stored);
        assertThat(repository.findByTrace(second)).containsExactly(stored);
        assertThat(repository.findByCorrelation(definitionName, secondCorrelation.keyValue()))
                .contains(stored);
        assertThat(repository.project(merged, first, NOW.plusSeconds(3))).isZero();
        assertThat(count("operation_instance")).isEqualTo(1);
        assertThat(count("operation_trace")).isEqualTo(2);
        assertThat(count("operation_correlation")).isEqualTo(2);
    }

    @Test
    @DisplayName("поздний ERROR спан обновляет member и агрегат без нового instance")
    void lateErrorUpdatesExistingProjection() {
        TraceId traceId = TraceId.fromUuid(UUID.randomUUID());
        Correlation correlation = seedSuccessful(traceId, "session-error", DAY);
        BusinessOperation operation = operation(List.of(traceId), List.of(correlation), false);
        repository.project(operation, traceId, NOW);
        assertThat(repository
                        .findByCorrelation(definitionName, correlation.keyValue())
                        .orElseThrow()
                        .hasErrors())
                .isFalse();

        seedError(traceId, "session-error", DAY.plusSeconds(1));
        repository.project(operation, traceId, NOW.plusSeconds(1));

        StoredOperation stored = repository
                .findByCorrelation(definitionName, correlation.keyValue())
                .orElseThrow();
        assertThat(stored.hasErrors()).isTrue();
        assertThat(stored.memberIds()).containsExactly(traceId);
        assertThat(count("operation_instance")).isEqualTo(1);
        assertThat(count("operation_trace")).isEqualTo(1);
    }

    @Test
    @DisplayName("pending не зависит от checkpoint, а смена fingerprint очищает проекцию для повторной обработки")
    void checkpointResumeAndFingerprintReset() {
        Correlation first = seedSuccessful(TraceId.fromUuid(UUID.randomUUID()), "checkpoint-a", DAY);
        Correlation second = seedSuccessful(TraceId.fromUuid(UUID.randomUUID()), "checkpoint-b", DAY.plusSeconds(1));
        String fingerprint = DefinitionFingerprint.of(definition);
        repository.createCheckpoint(new ProjectionCheckpoint(definitionName, fingerprint, null, null, NOW));

        List<OperationWorkRequest> initial = workRequests.nextPending(10);
        assertThat(initial).hasSize(2);
        workRequests.markProcessed(initial.getFirst());
        assertThat(workRequests.nextPending(10)).containsExactly(initial.getLast());
        assertThat(repository.latestReceivedAt(definition.keys()))
                .contains(second.spanStart().plus(Duration.ofMinutes(5)));
        transactions.executeWithoutResult(status -> {
            assertThat(Boolean.TRUE.equals(repository.tryLock(definitionName))).isTrue();
            TransactionTemplate competing = new TransactionTemplate(transactionManager);
            competing.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            assertThat(Boolean.FALSE.equals(competing.execute(other -> repository.tryLock(definitionName))))
                    .isTrue();
        });

        repository.project(operation(List.of(first.traceId()), List.of(first), false), first.traceId(), NOW);
        assertThat(count("operation_instance")).isEqualTo(1);
        String changed = DefinitionFingerprint.of(
                new BusinessOperationDefinition(definitionName, "Changed", List.of("session_id", "user_id")));
        repository.resetProjection(definitionName, changed, NOW.plusSeconds(2));
        workRequests.requeueLiveTraces(NOW);

        assertThat(count("operation_instance")).isZero();
        ProjectionCheckpoint checkpoint = repository.checkpoint(definitionName).orElseThrow();
        assertThat(checkpoint.fingerprint()).isEqualTo(changed);
        assertThat(checkpoint.lastTraceId()).isNull();
        assertThat(checkpoint.lastReceivedAt()).isNull();
        List<TraceId> expected =
                initial.stream().map(OperationWorkRequest::traceId).toList();
        assertThat(workRequests.nextPending(1000))
                .filteredOn(request -> expected.contains(request.traceId()))
                .extracting(OperationWorkRequest::traceId)
                .containsExactlyElementsOf(expected);
    }

    @Test
    @DisplayName("concurrent upsert увеличивает request_version и stale CAS не закрывает свежую работу")
    void staleMarkDoesNotCloseConcurrentRequest() {
        TraceId traceId = TraceId.fromUuid(UUID.randomUUID());
        workRequests.request(List.of(traceId.toUuid()), NOW);
        OperationWorkRequest captured = workRequests.nextPending(1).getFirst();
        assertThat(captured.requestVersion()).isEqualTo(1);

        workRequests.request(List.of(traceId.toUuid()), NOW.plusSeconds(1));
        workRequests.markProcessed(captured);

        OperationWorkRequest pending = workRequests.nextPending(1).getFirst();
        assertThat(pending.traceId()).isEqualTo(traceId);
        assertThat(pending.requestVersion()).isEqualTo(2);
        workRequests.markProcessed(pending);
        assertThat(workRequests.nextPending(10)).isEmpty();
    }

    @Test
    @DisplayName("ordinary cleanup удаляет неактивную операцию, important живёт до последнего member expiry")
    void cleanupHonoursImportantExpiry() {
        Correlation ordinary = seedSuccessful(TraceId.fromUuid(UUID.randomUUID()), "ordinary-cleanup", DAY);
        repository.project(operation(List.of(ordinary.traceId()), List.of(ordinary), false), ordinary.traceId(), NOW);
        assertThat(repository.cleanup(NOW.plus(Duration.ofHours(2)), Duration.ofHours(1)))
                .isEqualTo(1);
        assertThat(repository.findByCorrelation(definitionName, ordinary.keyValue()))
                .isEmpty();

        TraceId important = TraceId.fromUuid(UUID.randomUUID());
        Correlation correlation = seedSuccessful(important, "important-cleanup", DAY);
        TestRoles.asIngester();
        importantWriter.copyImportant(
                List.of(new ImportantTraceCopy(
                        important.toUuid(),
                        RECEIVED,
                        RECEIVED,
                        false,
                        List.of(new ImportantTraceCopy.RuleMatch(UUID.randomUUID(), "Important", EXPIRES)))),
                NOW);
        TestRoles.asQuery();
        repository.project(operation(List.of(important), List.of(correlation), false), important, NOW);

        assertThat(repository.cleanup(EXPIRES.minusSeconds(1), Duration.ofHours(1)))
                .isZero();
        assertThat(repository.findByCorrelation(definitionName, correlation.keyValue()))
                .isPresent();
        assertThat(repository.cleanup(EXPIRES, Duration.ofHours(1))).isEqualTo(1);
        assertThat(repository.findByCorrelation(definitionName, correlation.keyValue()))
                .isEmpty();
    }

    private BusinessOperation operation(List<TraceId> traces, List<Correlation> correlations, boolean truncated) {
        return new BusinessOperation(definition, new TreeSet<>(traces), correlations, truncated);
    }

    private Correlation seedSuccessful(TraceId traceId, String value, Instant start) {
        return seed(traceId, value, start, aSpan());
    }

    private Correlation seedError(TraceId traceId, String value, Instant start) {
        return seed(traceId, value, start, aSpan().error());
    }

    private Correlation seed(TraceId traceId, String value, Instant start, SpanBuilder span) {
        seeded.add(traceId);
        SpanId spanId = new SpanId(Math.abs(UUID.randomUUID().getLeastSignificantBits()));
        TestRoles.asIngester();
        span.traceId(traceId)
                .spanId(spanId.toHex())
                .start(start)
                .attributes(attributes().put("session_id", value).build());
        spans.write(IngestBatchBuilder.aBatch()
                .receivedAt(start.plus(Duration.ofMinutes(5)))
                .searchableKeys("session_id")
                .span(span.build(), "projection-test")
                .build());
        TestRoles.asQuery();
        return new Correlation(traceId, spanId, "session_id", value, start);
    }

    private long count(String table) {
        String sql = switch (table) {
            case "operation_instance" ->
                "SELECT count(*) FROM tc.operation_instance WHERE definition_name = :definition";
            case "operation_trace" -> """
                    SELECT count(*) FROM tc.operation_trace m
                    JOIN tc.operation_instance i ON i.id = m.operation_id
                    WHERE i.definition_name = :definition
                    """;
            case "operation_correlation" ->
                "SELECT count(*) FROM tc.operation_correlation WHERE definition_name = :definition";
            default -> throw new IllegalArgumentException("unknown table");
        };
        return Objects.requireNonNull(
                jdbc.queryForObject(sql, Map.of("definition", definitionName), Long.class), "count returned no row");
    }

    private void cleanUp() {
        TestRoles.clear();
        jdbc.update(
                "DELETE FROM tc.operation_instance WHERE definition_name = :definition",
                Map.of("definition", definitionName));
        jdbc.update(
                "DELETE FROM tc.operation_projection_checkpoint WHERE definition_name = :definition",
                Map.of("definition", definitionName));
        jdbc.update("DELETE FROM tc.operation_work_request", Map.of());
        if (!seeded.isEmpty()) {
            List<UUID> ids = seeded.stream().map(TraceId::toUuid).toList();
            jdbc.update("DELETE FROM tc.important_trace WHERE trace_id IN (:ids)", Map.of("ids", ids));
            jdbc.update("DELETE FROM tc.trace_attribute WHERE trace_id IN (:ids)", Map.of("ids", ids));
            jdbc.update("DELETE FROM tc.span WHERE trace_id IN (:ids)", Map.of("ids", ids));
            importantWriter.deleteOrphanedResources(100);
            seeded.clear();
        }
        TestRoles.clear();
    }
}
