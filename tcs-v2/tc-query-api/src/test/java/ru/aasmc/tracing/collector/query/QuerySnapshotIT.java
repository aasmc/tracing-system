package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.sql.Connection;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.domain.trace.TraceSummary;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchReadSession;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchTraceReader;
import ru.aasmc.tracing.collector.opensearch.schema.IndexNames;
import ru.aasmc.tracing.collector.persistence.ImportantTraceCopy;
import ru.aasmc.tracing.collector.persistence.ImportantTraceWriter;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.persistence.TraceSummaryRepository;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.testinfra.JdbcProbe;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TestRoles;

@QueryApiIT
class QuerySnapshotIT {

    private static final Instant DAY = Instant.parse("2035-12-01T00:00:00Z");
    private static final Instant RECEIVED = DAY.plus(Duration.ofMinutes(5));
    private static final Instant NOW = DAY.plus(Duration.ofHours(2));
    private static final Instant EXPIRES = NOW.plus(Duration.ofDays(1));

    private final TraceAssembler assembler;
    private final OpenSearchClient openSearch;
    private final OpenSearchQueryExecutor queryExecutor;
    private final OpenSearchTraceReader ordinaryReader;
    private final TraceSummaryRepository summaries;
    private final QueryTransactions transactions;
    private final SpanBatchWriter spans;
    private final ImportantTraceWriter importantWriter;
    private final PartitionRepository partitions;
    private final DataSource dataSource;
    private final NamedParameterJdbcTemplate jdbc;
    private final MutableClock clock;
    private final List<TraceId> seeded = new ArrayList<>();
    private ExecutorService executor;

    QuerySnapshotIT(
            TraceAssembler assembler,
            OpenSearchClient openSearch,
            OpenSearchQueryExecutor queryExecutor,
            OpenSearchTraceReader ordinaryReader,
            TraceSummaryRepository summaries,
            QueryTransactions transactions,
            SpanBatchWriter spans,
            ImportantTraceWriter importantWriter,
            PartitionRepository partitions,
            DataSource dataSource,
            NamedParameterJdbcTemplate jdbc,
            MutableClock clock) {
        this.assembler = assembler;
        this.openSearch = openSearch;
        this.queryExecutor = queryExecutor;
        this.ordinaryReader = ordinaryReader;
        this.summaries = summaries;
        this.transactions = transactions;
        this.spans = spans;
        this.importantWriter = importantWriter;
        this.partitions = partitions;
        this.dataSource = dataSource;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @BeforeEach
    void setUp() {
        cleanUp();
        clock.setInstant(NOW);
        executor = Executors.newFixedThreadPool(2);
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(3)), Duration.ofMinutes(10));
        TestRoles.clear();
    }

    @AfterEach
    void tearDown() {
        if (executor != null) {
            executor.shutdownNow();
        }
        cleanUp();
        clock.reset();
    }

    @Test
    @DisplayName("read операция действительно выполняется в PostgreSQL REPEATABLE READ")
    void repeatableReadIsActive() {
        TestRoles.asQuery();
        String isolation = transactions.read(() -> Objects.requireNonNull(
                jdbc.queryForObject("SELECT current_setting('transaction_isolation')", Map.of(), String.class),
                "isolation returned no row"));

        assertThat(isolation).isEqualTo("repeatable read");
    }

    @Test
    @DisplayName("cleanup после routing не приводит к ложному 404 или missing summary")
    void cleanupAfterRegistryReadKeepsOneSnapshot() throws Exception {
        TraceId traceId = TestTraces.traceId();
        seedImportant(traceId, EXPIRES);

        try (Connection blocker = dataSource.getConnection();
                Statement lock = blocker.createStatement()) {
            blocker.setAutoCommit(false);
            NamedParameterJdbcTemplate blockerJdbc = connectionJdbc(blocker);
            deleteImportant(traceId, blockerJdbc);
            lock.execute("LOCK TABLE tc.important_span IN ACCESS EXCLUSIVE MODE");
            Future<TraceView> reading = readTrace(traceId);
            awaitLock("tc.important_span");
            blocker.commit();

            TraceView view = reading.get(5, TimeUnit.SECONDS);
            assertThat(view.spans()).hasSize(1);
            assertThat(view.summary().spanCount()).isEqualTo(1);
            assertThat(view.summary().important()).isTrue();
        } finally {
            TestRoles.clear();
        }
    }

    @Test
    @DisplayName("удаление ordinary bucket после создания PIT отклоняется без частичного view")
    void ordinaryDropDuringReadIsRejectedWithoutPartialView() throws Exception {
        TraceId traceId = TestTraces.traceId();
        seedOrdinary(traceId);
        String index = IndexNames.bucket("tc-span-v1-", RECEIVED).name();

        try (OpenSearchReadSession session = queryExecutor.open("tc-span-read-v1")) {
            openSearch.indices().delete(delete -> delete.index(index));
            assertThatThrownBy(() -> ordinaryReader.spans(session, traceId, 10)).isInstanceOf(RuntimeException.class);
        } finally {
            TestRoles.clear();
        }
    }

    @Test
    @DisplayName("batch summary не теряет ordinary и important ID при cleanup между statements")
    void batchSummaryKeepsBothIds() throws Exception {
        TraceId important = TestTraces.traceId();
        TraceId ordinary = TestTraces.traceId();
        seedImportant(important, EXPIRES);
        seedOrdinary(ordinary);

        try (Connection blocker = dataSource.getConnection();
                Statement lock = blocker.createStatement()) {
            blocker.setAutoCommit(false);
            NamedParameterJdbcTemplate blockerJdbc = connectionJdbc(blocker);
            deleteImportant(important, blockerJdbc);
            lock.execute("LOCK TABLE tc.important_span IN ACCESS EXCLUSIVE MODE");
            Future<List<TraceSummary>> reading = executor.submit(() -> {
                TestRoles.asQuery();
                try {
                    return transactions.read(() -> summaries.summaries(List.of(important, ordinary)));
                } finally {
                    TestRoles.clear();
                }
            });
            awaitLock("tc.important_span");
            blocker.commit();

            assertThat(reading.get(5, TimeUnit.SECONDS))
                    .extracting(TraceSummary::traceId)
                    .containsExactlyInAnyOrder(important, ordinary);
        } finally {
            TestRoles.clear();
        }
    }

    private Future<TraceView> readTrace(TraceId traceId) {
        return executor.submit(() -> {
            TestRoles.asQuery();
            try {
                return assembler.assemble(traceId);
            } finally {
                TestRoles.clear();
            }
        });
    }

    private void seedImportant(TraceId traceId, Instant expiresAt) {
        seedOrdinary(traceId);
        TestRoles.asIngester();
        importantWriter.copyImportant(
                List.of(new ImportantTraceCopy(
                        traceId.toUuid(),
                        RECEIVED,
                        RECEIVED,
                        false,
                        List.of(new ImportantTraceCopy.RuleMatch(UUID.randomUUID(), "Snapshot", expiresAt)))),
                NOW);
        TestRoles.clear();
    }

    private void seedOrdinary(TraceId traceId) {
        seeded.add(traceId);
        TestRoles.asIngester();
        spans.write(IngestBatchBuilder.aBatch()
                .receivedAt(RECEIVED)
                .span(
                        aSpan().traceId(traceId)
                                .spanId(TestTraces.spanId().toHex())
                                .start(DAY.plus(Duration.ofMinutes(1)))
                                .build(),
                        "snapshot-resource")
                .build());
        TestRoles.clear();
    }

    private void commitImportantCopy(TraceId traceId, NamedParameterJdbcTemplate connectionJdbc) {
        connectionJdbc.update(
                """
                INSERT INTO tc.important_trace
                    (trace_id, first_received_at, last_received_at, expires_at, has_errors, created_at, updated_at)
                VALUES (:traceId, :receivedAt, :receivedAt, :expiresAt, false, :now, :now)
                """,
                new MapSqlParameterSource()
                        .addValue("traceId", traceId.toUuid())
                        .addValue("receivedAt", Timestamp.from(RECEIVED))
                        .addValue("expiresAt", Timestamp.from(EXPIRES))
                        .addValue("now", Timestamp.from(NOW)));
        connectionJdbc.update(
                """
                INSERT INTO tc.important_span
                    (received_at, start_time, span_id, duration_ns, parent_span_id, resource_hash, trace_id,
                     flags, kind, status_code, service_name, name, scope_name)
                VALUES (:receivedAt, :startTime, 1, 1000, NULL, 1, :traceId,
                        1, 0, 0, 'snapshot-resource', 'op', 'test')
                """,
                new MapSqlParameterSource()
                        .addValue("receivedAt", Timestamp.from(RECEIVED))
                        .addValue("startTime", Timestamp.from(DAY.plus(Duration.ofMinutes(1))))
                        .addValue("traceId", traceId.toUuid()));
    }

    private void dropOrdinary(TraceId traceId, NamedParameterJdbcTemplate connectionJdbc) {
        connectionJdbc.update("DELETE FROM tc.trace_attribute WHERE trace_id = :id", Map.of("id", traceId.toUuid()));
        connectionJdbc.update("DELETE FROM tc.span WHERE trace_id = :id", Map.of("id", traceId.toUuid()));
    }

    private void deleteImportant(TraceId traceId, NamedParameterJdbcTemplate connectionJdbc) {
        connectionJdbc.update("DELETE FROM tc.important_trace WHERE trace_id = :id", Map.of("id", traceId.toUuid()));
    }

    private static NamedParameterJdbcTemplate connectionJdbc(Connection connection) {
        return new NamedParameterJdbcTemplate(new SingleConnectionDataSource(connection, true));
    }

    private void awaitLock(String tableFragment) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        String sql = """
                SELECT count(*) FROM pg_stat_activity
                WHERE datname = current_database() AND wait_event_type = 'Lock' AND query LIKE :fragment
                """;
        Map<String, ?> parameters = Map.of("fragment", "%" + tableFragment + "%");
        while (System.nanoTime() < deadline) {
            Long waiting = JdbcProbe.superuser().scalar(Long.class, sql, parameters);
            if (Objects.requireNonNull(waiting, "lock count returned no row") > 0) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("query did not block on " + tableFragment);
    }

    private void cleanUp() {
        TestRoles.clear();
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
