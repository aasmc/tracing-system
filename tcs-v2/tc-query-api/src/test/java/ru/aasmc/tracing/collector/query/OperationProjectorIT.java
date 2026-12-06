package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.ImportantTraceCopy;
import ru.aasmc.tracing.collector.persistence.ImportantTraceWriter;
import ru.aasmc.tracing.collector.persistence.JdbcImportantTraceWriter;
import ru.aasmc.tracing.collector.persistence.JdbcOperationWorkRequestRepository;
import ru.aasmc.tracing.collector.persistence.JdbcSpanBatchWriter;
import ru.aasmc.tracing.collector.persistence.OperationProjectionRepository;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.persistence.ProjectionCheckpoint;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.collector.testmodel.domain.IdpScenario;
import ru.aasmc.tracing.testinfra.JdbcProbe;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TestRoles;

@QueryApiIT(
        properties = {
            "tcs.business-operations.definitions[0].name=projection.idp.login",
            "tcs.business-operations.definitions[0].keys[0]=" + IdpScenario.SESSION_KEY,
            "tcs.business-operations.definitions[0].keys[1]=" + IdpScenario.CODE_KEY
        })
class OperationProjectorIT {

    private static final Instant DAY = Instant.parse("2036-02-01T00:00:00Z");
    private static final Instant NOW = DAY.plus(Duration.ofHours(2));
    private static final Instant EXPIRES = NOW.plus(Duration.ofDays(1));

    private final OperationProjector projector;
    private final OperationProjectionRepository repository;
    private final BusinessOperationService service;
    private final SpanBatchWriter spans;
    private final PartitionRepository partitions;
    private final ImportantTraceWriter importantWriter;
    private final NamedParameterJdbcTemplate jdbc;
    private final DataSource dataSource;
    private final MeterRegistry metrics;
    private final MutableClock clock;
    private final IdpLoginFixture fixture;
    private final List<TraceId> seeded = new ArrayList<>();

    OperationProjectorIT(
            OperationProjector projector,
            OperationProjectionRepository repository,
            BusinessOperationService service,
            SpanBatchWriter spans,
            PartitionRepository partitions,
            ImportantTraceWriter importantWriter,
            NamedParameterJdbcTemplate jdbc,
            DataSource dataSource,
            MeterRegistry metrics,
            MutableClock clock) {
        this.projector = projector;
        this.repository = repository;
        this.service = service;
        this.spans = spans;
        this.partitions = partitions;
        this.importantWriter = importantWriter;
        this.jdbc = jdbc;
        this.dataSource = dataSource;
        this.metrics = metrics;
        this.clock = clock;
        this.fixture = new IdpLoginFixture(spans, partitions);
    }

    @BeforeEach
    void setUp() {
        cleanUp();
        clock.setInstant(NOW);
        TestRoles.asIngester();
        new TestPartitions(partitions)
                .ensure(DAY.minus(Duration.ofHours(1)), DAY.plus(Duration.ofHours(3)), Duration.ofMinutes(10));
        TestRoles.asQuery();
    }

    @AfterEach
    void tearDown() {
        cleanUp();
        clock.reset();
    }

    @Test
    @DisplayName("initial build использует committed traces, replay не двигает batch и метрики post-commit")
    void initialBuildCheckpointAndReplay() {
        IdpLoginFixture.Login login = fixture.seed(DAY);
        seeded.addAll(List.of(login.t1(), login.t2(), login.t3()));
        double metricsBefore = metrics.get("tcs.operation.projection.traces")
                .tag("definition", "projection.idp.login")
                .counter()
                .count();

        int processed = projector.runOnce();
        assertThat(processed).isGreaterThanOrEqualTo(3);
        assertThat(repository.findByCorrelation(
                        "projection.idp.login", new KeyValue(IdpScenario.SESSION_KEY, login.session())))
                .hasValueSatisfying(
                        operation -> assertThat(operation.memberIds()).hasSize(3));
        ProjectionCheckpoint checkpoint =
                repository.checkpoint("projection.idp.login").orElseThrow();
        assertThat(checkpoint.lastTraceId()).isNotNull();
        assertThat(metrics.get("tcs.operation.projection.traces")
                        .tag("definition", "projection.idp.login")
                        .counter()
                        .count())
                .isEqualTo(metricsBefore + processed);

        assertThat(projector.runOnce()).isZero();
        assertThat(repository.findByCorrelation(
                        "projection.idp.login", new KeyValue(IdpScenario.SESSION_KEY, login.session())))
                .hasValueSatisfying(
                        operation -> assertThat(operation.memberIds()).hasSize(3));
    }

    @Test
    @DisplayName("initial requeue дедуплицирует multi-span trace и завершает его queue request за один pass")
    void initialBuildDeduplicatesMultiSpanTrace() {
        TraceId traceId = TestTraces.traceId();
        seeded.add(traceId);
        TestRoles.asIngester();
        spans.write(IngestBatchBuilder.aBatch()
                .receivedAt(DAY.plus(Duration.ofMinutes(5)))
                .searchableKeys(IdpScenario.SESSION_KEY)
                .span(
                        aSpan().traceId(traceId)
                                .spanId(TestTraces.spanId().toHex())
                                .start(DAY)
                                .attributes(attributes()
                                        .put(IdpScenario.SESSION_KEY, "initial-multi")
                                        .build())
                                .build(),
                        "projection-test")
                .span(
                        aSpan().traceId(traceId)
                                .spanId(TestTraces.spanId().toHex())
                                .start(DAY.plusSeconds(1))
                                .build(),
                        "projection-test")
                .build());
        TestRoles.asQuery();

        assertThat(projector.runOnce()).isGreaterThanOrEqualTo(1);

        BusinessOperationView view =
                service.operation("projection.idp.login", new KeyValue(IdpScenario.SESSION_KEY, "initial-multi"));
        assertThat(view.traces()).hasSize(1);
        assertThat(view.traces().getFirst().summary().traceId()).isEqualTo(traceId.toHex());
        assertThat(view.traces().getFirst().summary().spanCount()).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                        SELECT request_version = processed_version FROM tc.operation_work_request
                        WHERE trace_id = :traceId
                        """, Map.of("traceId", traceId.toUuid()), Boolean.class))
                .isTrue();
    }

    @Test
    @DisplayName("late bridge объединяет операции через настоящий linker и следующий checkpoint batch")
    void lateBridgeUsesProjectorAndLinker() {
        TraceId first = seed(Map.of(IdpScenario.SESSION_KEY, "bridge-a"), DAY);
        TraceId second = seed(Map.of(IdpScenario.CODE_KEY, "bridge-b"), DAY.plusSeconds(1));
        assertThat(projector.runOnce()).isGreaterThanOrEqualTo(2);
        UUID firstId = repository
                .findByCorrelation("projection.idp.login", new KeyValue(IdpScenario.SESSION_KEY, "bridge-a"))
                .orElseThrow()
                .id();
        UUID secondId = repository
                .findByCorrelation("projection.idp.login", new KeyValue(IdpScenario.CODE_KEY, "bridge-b"))
                .orElseThrow()
                .id();

        seed(Map.of(IdpScenario.SESSION_KEY, "bridge-a", IdpScenario.CODE_KEY, "bridge-b"), DAY.plusSeconds(2));
        assertThat(projector.runOnce()).isGreaterThanOrEqualTo(1);

        assertThat(repository.findByCorrelation(
                        "projection.idp.login", new KeyValue(IdpScenario.SESSION_KEY, "bridge-a")))
                .hasValueSatisfying(operation -> {
                    assertThat(operation.id()).isEqualTo(firstId.compareTo(secondId) < 0 ? firstId : secondId);
                    assertThat(operation.memberIds()).hasSize(3);
                });
        assertThat(projector.runOnce()).isZero();
    }

    @Test
    @DisplayName("important operation сохраняет доступного member с partial=true и удаляется после его expiry")
    void importantPartialRetention() {
        IdpLoginFixture.Login login = fixture.seed(DAY);
        seeded.addAll(List.of(login.t1(), login.t2(), login.t3()));
        projector.runOnce();
        copyImportant(login.t1());
        projector.runOnce();
        for (TraceId traceId : List.of(login.t1(), login.t2(), login.t3())) {
            dropOrdinary(traceId);
        }

        BusinessOperationView view =
                service.operation("projection.idp.login", new KeyValue(IdpScenario.SESSION_KEY, login.session()));
        assertThat(view.traces()).hasSize(1);
        assertThat(view.traces().getFirst().summary().traceId())
                .isEqualTo(login.t1().toHex());
        assertThat(view.traces().getFirst().summary().important()).isTrue();
        assertThat(view.traces().getFirst().linkingValues())
                .containsExactly(new BusinessOperationView.LinkingValue(
                        IdpScenario.SESSION_KEY, login.session(), login.s1().toHex()));
        assertThat(view.partial()).isTrue();
        assertThat(view.dataAsOf()).isNotNull();
        repository.cleanup(EXPIRES.minusSeconds(1), Duration.ofHours(1));
        assertThat(repository.findByCorrelation(
                        "projection.idp.login", new KeyValue(IdpScenario.SESSION_KEY, login.session())))
                .isPresent();

        clock.setInstant(EXPIRES);
        repository.cleanup(EXPIRES, Duration.ofHours(1));
        assertThat(service.operation("projection.idp.login", new KeyValue(IdpScenario.SESSION_KEY, login.session()))
                        .traces())
                .isEmpty();
    }

    @Test
    @DisplayName("fingerprint rebuild восстанавливает important-only операцию после ordinary и completed queue cleanup")
    void fingerprintRebuildRestoresImportantOnlyOperation() {
        TraceId traceId = seed(Map.of(IdpScenario.SESSION_KEY, "important-rebuild"), DAY);
        projector.runOnce();
        copyImportant(traceId);
        projector.runOnce();
        dropOrdinary(traceId);
        clock.setInstant(NOW.plus(Duration.ofHours(2)));

        assertThat(projector.runOnce()).isZero();
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM tc.operation_work_request WHERE trace_id = :traceId",
                        Map.of("traceId", traceId.toUuid()),
                        Long.class))
                .isZero();
        assertThat(service.operation("projection.idp.login", new KeyValue(IdpScenario.SESSION_KEY, "important-rebuild"))
                        .traces())
                .hasSize(1);
        jdbc.update("""
                UPDATE tc.operation_projection_checkpoint SET definition_fingerprint = 'before-rebuild'
                WHERE definition_name = 'projection.idp.login'
                """, Map.of());

        assertThat(projector.runOnce()).isGreaterThanOrEqualTo(1);

        BusinessOperationView restored =
                service.operation("projection.idp.login", new KeyValue(IdpScenario.SESSION_KEY, "important-rebuild"));
        assertThat(restored.traces()).hasSize(1);
        assertThat(restored.traces().getFirst().summary().traceId()).isEqualTo(traceId.toHex());
        assertThat(restored.traces().getFirst().summary().important()).isTrue();
        assertThat(restored.traces().getFirst().linkingValues())
                .extracting(BusinessOperationView.LinkingValue::value)
                .containsExactly("important-rebuild");
    }

    @Test
    @DisplayName("ранний received_at, закоммиченный после другого trace, остаётся pending и проецируется")
    void earlyWriterCommittedAfterCheckpointIsProcessed() throws Exception {
        TraceId early = TestTraces.traceId();
        seeded.add(early);
        TestRoles.asIngester();
        try (Connection connection = dataSource.getConnection()) {
            TestRoles.asQuery();
            connection.setAutoCommit(false);
            NamedParameterJdbcTemplate connectionJdbc = connectionJdbc(connection);
            JdbcSpanBatchWriter writer =
                    new JdbcSpanBatchWriter(connectionJdbc, new JdbcOperationWorkRequestRepository(connectionJdbc));
            writer.write(IngestBatchBuilder.aBatch()
                    .receivedAt(DAY.plus(Duration.ofMinutes(5)))
                    .searchableKeys(IdpScenario.SESSION_KEY)
                    .span(
                            aSpan().traceId(early)
                                    .spanId(TestTraces.spanId().toHex())
                                    .start(DAY)
                                    .attributes(attributes()
                                            .put(IdpScenario.SESSION_KEY, "early-commit")
                                            .build())
                                    .build(),
                            "early-projection-test")
                    .build());

            seed(Map.of(IdpScenario.SESSION_KEY, "later-commit"), DAY.plusSeconds(30));
            assertThat(projector.runOnce()).isGreaterThanOrEqualTo(1);
            assertThat(repository.findByCorrelation(
                            "projection.idp.login", new KeyValue(IdpScenario.SESSION_KEY, "early-commit")))
                    .isEmpty();
            connection.commit();

            assertThat(projector.runOnce()).isGreaterThanOrEqualTo(1);
            assertThat(repository.findByCorrelation(
                            "projection.idp.login", new KeyValue(IdpScenario.SESSION_KEY, "early-commit")))
                    .hasValueSatisfying(
                            operation -> assertThat(operation.memberIds()).containsExactly(early));
        } finally {
            TestRoles.asQuery();
        }
    }

    @Test
    @DisplayName("поздний ERROR без definition keys публикует trace и обновляет существующую операцию")
    void lateErrorWithoutDefinitionKeysIsProcessed() {
        TraceId traceId = seed(Map.of(IdpScenario.SESSION_KEY, "late-error"), DAY);
        projector.runOnce();
        UUID operationId = repository
                .findByCorrelation("projection.idp.login", new KeyValue(IdpScenario.SESSION_KEY, "late-error"))
                .orElseThrow()
                .id();

        TestRoles.asIngester();
        spans.write(IngestBatchBuilder.aBatch()
                .receivedAt(DAY.minus(Duration.ofMinutes(5)))
                .span(
                        aSpan().traceId(traceId)
                                .spanId(TestTraces.spanId().toHex())
                                .start(DAY.plusSeconds(1))
                                .error()
                                .build(),
                        "projection-test")
                .build());
        TestRoles.asQuery();
        assertThat(projector.runOnce()).isGreaterThanOrEqualTo(1);

        assertThat(repository.findByCorrelation(
                        "projection.idp.login", new KeyValue(IdpScenario.SESSION_KEY, "late-error")))
                .hasValueSatisfying(operation -> {
                    assertThat(operation.id()).isEqualTo(operationId);
                    assertThat(operation.hasErrors()).isTrue();
                    assertThat(operation.memberIds()).containsExactly(traceId);
                });
        assertThat(projectedOperationCount()).isEqualTo(1);
    }

    @Test
    @DisplayName(
            "important commit после cleanup snapshot оставляет pending и восстанавливает операцию после ordinary expiry")
    void importantCommitAfterCleanupSnapshotRestoresOperation() throws Exception {
        TraceId traceId = seed(Map.of(IdpScenario.SESSION_KEY, "late-important"), DAY);
        projector.runOnce();
        clock.setInstant(NOW.plus(Duration.ofHours(2)));
        TestRoles.asIngester();
        try (Connection connection = dataSource.getConnection()) {
            TestRoles.asQuery();
            connection.setAutoCommit(false);
            NamedParameterJdbcTemplate connectionJdbc = connectionJdbc(connection);
            JdbcImportantTraceWriter writer = new JdbcImportantTraceWriter(
                    connectionJdbc, new JdbcOperationWorkRequestRepository(connectionJdbc));
            copyImportant(writer, traceId);

            CompletableFuture<Integer> cleanup = CompletableFuture.supplyAsync(() -> {
                TestRoles.asQuery();
                try {
                    return projector.runOnce();
                } finally {
                    TestRoles.clear();
                }
            });
            awaitQueueCleanupLock();
            connection.commit();
            assertThat(cleanup.get(5, TimeUnit.SECONDS)).isZero();
            assertThat(repository.findByCorrelation(
                            "projection.idp.login", new KeyValue(IdpScenario.SESSION_KEY, "late-important")))
                    .isEmpty();
            dropOrdinary(traceId);

            assertThat(projector.runOnce()).isGreaterThanOrEqualTo(1);
            BusinessOperationView view =
                    service.operation("projection.idp.login", new KeyValue(IdpScenario.SESSION_KEY, "late-important"));
            assertThat(view.traces()).hasSize(1);
            assertThat(view.traces().getFirst().summary().traceId()).isEqualTo(traceId.toHex());
            assertThat(view.traces().getFirst().summary().important()).isTrue();
            assertThat(view.traces().getFirst().linkingValues()).hasSize(1);
            BusinessOperationView.LinkingValue linking =
                    view.traces().getFirst().linkingValues().getFirst();
            assertThat(linking.key()).isEqualTo(IdpScenario.SESSION_KEY);
            assertThat(linking.value()).isEqualTo("late-important");
        } finally {
            TestRoles.asQuery();
        }
    }

    private TraceId seed(Map<String, String> values, Instant start) {
        TraceId traceId = TestTraces.traceId();
        seeded.add(traceId);
        var builder = attributes();
        values.forEach(builder::put);
        TestRoles.asIngester();
        spans.write(IngestBatchBuilder.aBatch()
                .receivedAt(start.plus(Duration.ofMinutes(5)))
                .searchableKeys(IdpScenario.SESSION_KEY, IdpScenario.CODE_KEY)
                .span(
                        aSpan().traceId(traceId)
                                .spanId(TestTraces.spanId().toHex())
                                .start(start)
                                .attributes(builder.build())
                                .build(),
                        "projection-test")
                .build());
        TestRoles.asQuery();
        return traceId;
    }

    private void copyImportant(TraceId traceId) {
        TestRoles.asIngester();
        copyImportant(importantWriter, traceId);
        TestRoles.asQuery();
    }

    private static void copyImportant(ImportantTraceWriter writer, TraceId traceId) {
        writer.copyImportant(
                List.of(new ImportantTraceCopy(
                        traceId.toUuid(),
                        DAY.plus(Duration.ofMinutes(5)),
                        DAY.plus(Duration.ofMinutes(5)),
                        false,
                        List.of(new ImportantTraceCopy.RuleMatch(UUID.randomUUID(), "Important", EXPIRES)))),
                NOW);
    }

    private long projectedOperationCount() {
        Long count = jdbc.queryForObject(
                "SELECT count(*) FROM tc.operation_instance WHERE definition_name = 'projection.idp.login'",
                Map.of(),
                Long.class);
        return count == null ? 0 : count;
    }

    private static NamedParameterJdbcTemplate connectionJdbc(Connection connection) {
        return new NamedParameterJdbcTemplate(new SingleConnectionDataSource(connection, true));
    }

    private static void awaitQueueCleanupLock() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        String sql = """
                SELECT count(*) FROM pg_stat_activity
                WHERE datname = current_database() AND wait_event_type = 'Lock'
                  AND query LIKE 'DELETE FROM tc.operation_work_request%'
                """;
        while (System.nanoTime() < deadline) {
            Long waiting = JdbcProbe.superuser().scalar(Long.class, sql, Map.of());
            if (Objects.requireNonNull(waiting, "lock count returned no row") > 0) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("projector did not block on concurrent work request");
    }

    private void dropOrdinary(TraceId traceId) {
        TestRoles.clear();
        jdbc.update("DELETE FROM tc.trace_attribute WHERE trace_id = :id", Map.of("id", traceId.toUuid()));
        jdbc.update("DELETE FROM tc.span WHERE trace_id = :id", Map.of("id", traceId.toUuid()));
        TestRoles.asQuery();
    }

    private void cleanUp() {
        TestRoles.clear();
        jdbc.update("DELETE FROM tc.operation_instance WHERE definition_name = 'projection.idp.login'", Map.of());
        jdbc.update(
                "DELETE FROM tc.operation_projection_checkpoint WHERE definition_name = 'projection.idp.login'",
                Map.of());
        jdbc.update("DELETE FROM tc.operation_work_request", Map.of());
        if (!seeded.isEmpty()) {
            List<UUID> ids = seeded.stream().map(TraceId::toUuid).toList();
            jdbc.update("DELETE FROM tc.important_trace WHERE trace_id IN (:ids)", Map.of("ids", ids));
            jdbc.update("DELETE FROM tc.trace_attribute WHERE trace_id IN (:ids)", Map.of("ids", ids));
            jdbc.update("DELETE FROM tc.span WHERE trace_id IN (:ids)", Map.of("ids", ids));
            importantWriter.deleteOrphanedResources(100);
            seeded.clear();
        }
    }
}
