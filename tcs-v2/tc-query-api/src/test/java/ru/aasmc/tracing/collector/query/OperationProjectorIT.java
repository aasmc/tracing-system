package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.Conflicts;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.Refresh;
import org.springframework.context.ApplicationContext;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.opensearch.operation.OpenSearchLeaseRepository;
import ru.aasmc.tracing.collector.opensearch.operation.OpenSearchOperationProjectionRepository;
import ru.aasmc.tracing.collector.opensearch.operation.OpenSearchOperationWorkRequestRepository;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchTraceReader;
import ru.aasmc.tracing.collector.persistence.ImportantTraceCopy;
import ru.aasmc.tracing.collector.persistence.ImportantTraceMetadataRepository;
import ru.aasmc.tracing.collector.persistence.ImportantTraceWriter;
import ru.aasmc.tracing.collector.persistence.OperationProjectionRepository;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequestRepository;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.persistence.ProjectionCheckpoint;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.persistence.TraceAttributeLinks;
import ru.aasmc.tracing.collector.persistence.TraceSummaryRepository;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.collector.testmodel.domain.IdpScenario;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TestRoles;
import tools.jackson.databind.JsonNode;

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
    private final OpenSearchOrdinaryFixture ordinary;
    private final OpenSearchClient openSearch;
    private final OpenSearchTraceReader ordinaryReader;
    private final OperationWorkRequestRepository workRequests;
    private final MeterRegistry metrics;
    private final MutableClock clock;
    private final ApplicationContext applicationContext;
    private final IdpLoginFixture fixture;
    private final List<TraceId> seeded = new ArrayList<>();

    OperationProjectorIT(
            OperationProjector projector,
            OperationProjectionRepository repository,
            BusinessOperationService service,
            SpanBatchWriter spans,
            PartitionRepository partitions,
            ImportantTraceWriter importantWriter,
            OpenSearchOrdinaryFixture ordinary,
            OpenSearchClient openSearch,
            OpenSearchTraceReader ordinaryReader,
            OperationWorkRequestRepository workRequests,
            MeterRegistry metrics,
            MutableClock clock,
            ApplicationContext applicationContext) {
        this.projector = projector;
        this.repository = repository;
        this.service = service;
        this.spans = spans;
        this.partitions = partitions;
        this.importantWriter = importantWriter;
        this.ordinary = ordinary;
        this.openSearch = openSearch;
        this.ordinaryReader = ordinaryReader;
        this.workRequests = workRequests;
        this.metrics = metrics;
        this.clock = clock;
        this.applicationContext = applicationContext;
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
        JsonNode work = workDocument(traceId);
        assertThat(work.get("processed_version").longValue())
                .isEqualTo(work.get("request_version").longValue());
        assertThat(work.get("pending").booleanValue()).isFalse();
    }

    @Test
    @DisplayName("два projector instances с разными owners не теряют и не дублируют логическую обработку")
    void twoProjectorInstancesDrainWithoutLossOrDuplication() {
        IdpLoginFixture.Login login = fixture.seed(DAY);
        seeded.addAll(List.of(login.t1(), login.t2(), login.t3()));
        OpenSearchLeaseRepository leases = applicationContext.getBean(OpenSearchLeaseRepository.class);
        OpenSearchOperationProjectionRepository secondProjection = new OpenSearchOperationProjectionRepository(
                openSearch,
                applicationContext.getBean(OpenSearchQueryExecutor.class),
                applicationContext.getBean(TraceSummaryRepository.class),
                applicationContext.getBean(ImportantTraceMetadataRepository.class),
                leases,
                "tc",
                "second-projector",
                clock,
                Duration.ofSeconds(5),
                Duration.ofMinutes(1));
        OpenSearchOperationWorkRequestRepository secondWork = new OpenSearchOperationWorkRequestRepository(
                openSearch,
                applicationContext.getBean(OpenSearchQueryExecutor.class),
                leases,
                "tc",
                "second-projector",
                clock);
        OperationProjector second = new OperationProjector(
                applicationContext.getBean(BusinessOperationProperties.class),
                secondProjection,
                secondWork,
                applicationContext.getBean(TraceAttributeLinks.class),
                applicationContext.getBean(OperationProjectionProperties.class),
                applicationContext.getBean(OperationProjectionMetrics.class),
                clock,
                applicationContext.getBean(RetentionSettings.class));

        CompletableFuture<Integer> firstRun = CompletableFuture.supplyAsync(projector::runOnce);
        CompletableFuture<Integer> secondRun = CompletableFuture.supplyAsync(second::runOnce);

        assertThat(firstRun.join() + secondRun.join()).isGreaterThanOrEqualTo(3);
        assertThat(workRequests.nextPending(100)).isEmpty();
        assertThat(secondWork.nextPending(100)).isEmpty();
        assertThat(repository.findByCorrelation(
                        "projection.idp.login", new KeyValue(IdpScenario.SESSION_KEY, login.session())))
                .hasValueSatisfying(
                        operation -> assertThat(operation.memberIds()).hasSize(3));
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
        assertThat(workCount(traceId)).isZero();
        assertThat(service.operation("projection.idp.login", new KeyValue(IdpScenario.SESSION_KEY, "important-rebuild"))
                        .traces())
                .hasSize(1);
        updateCheckpointFingerprint();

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
    @DisplayName("ранний received_at, опубликованный после другого trace, остаётся pending и проецируется")
    void earlyWriterCommittedAfterCheckpointIsProcessed() {
        TraceId early = TestTraces.traceId();
        seeded.add(early);
        TestRoles.asIngester();
        workRequests.request(List.of(early.toUuid()), DAY);
        seed(Map.of(IdpScenario.SESSION_KEY, "later-commit"), DAY.plusSeconds(30));
        assertThat(projector.runOnce()).isGreaterThanOrEqualTo(1);
        assertThat(repository.findByCorrelation(
                        "projection.idp.login", new KeyValue(IdpScenario.SESSION_KEY, "early-commit")))
                .isEmpty();

        spans.write(IngestBatchBuilder.aBatch()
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
        TestRoles.asQuery();

        assertThat(projector.runOnce()).isGreaterThanOrEqualTo(1);
        assertThat(repository.findByCorrelation(
                        "projection.idp.login", new KeyValue(IdpScenario.SESSION_KEY, "early-commit")))
                .hasValueSatisfying(
                        operation -> assertThat(operation.memberIds()).containsExactly(early));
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
    @DisplayName("important writer повторно ставит work request и восстанавливает операцию после ordinary expiry")
    void importantCommitAfterCleanupSnapshotRestoresOperation() throws Exception {
        TraceId traceId = seed(Map.of(IdpScenario.SESSION_KEY, "late-important"), DAY);
        projector.runOnce();
        clock.setInstant(NOW.plus(Duration.ofHours(2)));
        projector.runOnce();
        assertThat(repository.findByCorrelation(
                        "projection.idp.login", new KeyValue(IdpScenario.SESSION_KEY, "late-important")))
                .isEmpty();
        TestRoles.asIngester();
        copyImportant(importantWriter, traceId);
        ordinary.refreshImportant();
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
        TestRoles.asQuery();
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
        ordinary.refreshImportant();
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
        try {
            return openSearch
                    .search(
                            search -> search.index("tc-operation-v1")
                                    .size(0)
                                    .trackTotalHits(total -> total.enabled(true))
                                    .query(query -> query.term(term -> term.field("definition_name")
                                            .value(FieldValue.of("projection.idp.login")))),
                            JsonNode.class)
                    .hits()
                    .total()
                    .value();
        } catch (IOException exception) {
            throw new UncheckedIOException("Cannot count OpenSearch operations", exception);
        }
    }

    private JsonNode workDocument(TraceId traceId) {
        try {
            return openSearch
                    .get(
                            get -> get.index("tc-operation-work-v1")
                                    .id(traceId.toHex())
                                    .realtime(true),
                            JsonNode.class)
                    .source();
        } catch (IOException exception) {
            throw new UncheckedIOException("Cannot read OpenSearch work document", exception);
        }
    }

    private long workCount(TraceId traceId) {
        try {
            return openSearch
                    .search(
                            search -> search.index("tc-operation-work-v1")
                                    .size(0)
                                    .trackTotalHits(total -> total.enabled(true))
                                    .query(query -> query.term(
                                            term -> term.field("trace_id").value(FieldValue.of(traceId.toHex())))),
                            JsonNode.class)
                    .hits()
                    .total()
                    .value();
        } catch (IOException exception) {
            throw new UncheckedIOException("Cannot count OpenSearch work documents", exception);
        }
    }

    private void updateCheckpointFingerprint() {
        try {
            openSearch.update(
                    update -> update.index("tc-operation-checkpoint-v1")
                            .id("projection.idp.login")
                            .doc(Map.of("definition_fingerprint", "before-rebuild"))
                            .refresh(Refresh.True),
                    JsonNode.class);
        } catch (IOException exception) {
            throw new UncheckedIOException("Cannot change OpenSearch checkpoint fingerprint", exception);
        }
    }

    private void dropOrdinary(TraceId traceId) {
        TestRoles.clear();
        ordinary.delete(traceId);
        TestRoles.asQuery();
    }

    private void deleteOperationFixtures() {
        try {
            for (String index : List.of("operation", "operation-work", "operation-checkpoint", "lease")) {
                var response = openSearch.deleteByQuery(delete -> delete.index("tc-" + index + "-v1")
                        .query(query -> query.matchAll(all -> all))
                        .conflicts(Conflicts.Abort)
                        .refresh(Refresh.True));
                if (!response.failures().isEmpty() || response.versionConflicts() > 0) {
                    throw new IllegalStateException("OpenSearch operation fixture cleanup failed");
                }
            }
        } catch (IOException exception) {
            throw new UncheckedIOException("OpenSearch operation fixture cleanup failed", exception);
        }
    }

    private void cleanUp() {
        TestRoles.clear();
        deleteOperationFixtures();
        if (!seeded.isEmpty()) {
            List<UUID> ids = seeded.stream().map(TraceId::toUuid).toList();
            importantWriter.deleteOrphanedResources(100);
            seeded.clear();
        }
    }
}
