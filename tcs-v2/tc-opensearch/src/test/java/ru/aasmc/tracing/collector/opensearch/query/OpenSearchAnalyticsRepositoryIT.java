package ru.aasmc.tracing.collector.opensearch.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder.aBatch;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.springframework.test.context.ContextConfiguration;
import ru.aasmc.tracing.collector.domain.operation.BusinessOperation;
import ru.aasmc.tracing.collector.domain.operation.BusinessOperationDefinition;
import ru.aasmc.tracing.collector.domain.operation.Correlation;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.domain.trace.TraceSummary;
import ru.aasmc.tracing.collector.opensearch.operation.OpenSearchLeaseRepository;
import ru.aasmc.tracing.collector.opensearch.operation.OpenSearchOperationProjectionRepository;
import ru.aasmc.tracing.collector.opensearch.schema.IndexNames.Bucket;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchIndexRepository;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchSchemaProvisioner;
import ru.aasmc.tracing.collector.opensearch.write.OpenSearchSpanBatchWriter;
import ru.aasmc.tracing.collector.persistence.AnalyticsAggregate;
import ru.aasmc.tracing.collector.persistence.AnalyticsGroup;
import ru.aasmc.tracing.collector.persistence.AnalyticsWindow;
import ru.aasmc.tracing.collector.persistence.ImportantTraceMetadata;
import ru.aasmc.tracing.collector.persistence.ImportantTraceMetadataRepository;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequest;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequestRepository;
import ru.aasmc.tracing.collector.persistence.StoredOperation;
import ru.aasmc.tracing.collector.persistence.TraceSummaryRepository;
import ru.aasmc.tracing.testinfra.OpenSearchProbe;
import ru.aasmc.tracing.testinfra.OpenSearchTestContextInitializer;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;
import ru.aasmc.tracing.testinfra.it.OpenSearchTestApplication;

@TcIntegrationTest
@ContextConfiguration(classes = OpenSearchTestApplication.class, initializers = OpenSearchTestContextInitializer.class)
class OpenSearchAnalyticsRepositoryIT {

    private static final String PREFIX = "tc-test-os-operation-analytics";
    private static final Instant DAY = Instant.parse("2044-01-01T00:00:00Z");
    private static final Instant TO = DAY.plus(Duration.ofHours(1));
    private static final KeyValue K1 = new KeyValue("analytics.k1", "v1");
    private static final KeyValue K2 = new KeyValue("analytics.k2", "v2");
    private static final TraceId FIRST = TraceId.parse("44000000000000000000000000000001");
    private static final TraceId SECOND = TraceId.parse("44000000000000000000000000000002");
    private static final TraceId THIRD = TraceId.parse("44000000000000000000000000000003");

    private final OpenSearchClient client;
    private final OpenSearchProbe probe;
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final OpenSearchOperationProjectionRepository projection =
            mock(OpenSearchOperationProjectionRepository.class);
    private OpenSearchAnalyticsRepository analytics;
    private OpenSearchSpanBatchWriter writer;

    OpenSearchAnalyticsRepositoryIT(OpenSearchClient client) {
        this.client = client;
        probe = new OpenSearchProbe(client);
    }

    @BeforeEach
    void setUp() throws IOException {
        probe.reset(PREFIX);
        new OpenSearchSchemaProvisioner(client, PREFIX, Clock.fixed(DAY, ZoneOffset.UTC)).provision();
        OpenSearchIndexRepository indices = new OpenSearchIndexRepository(client, PREFIX);
        for (String family : List.of("span", "attribute", "resource")) {
            indices.ensureBuckets(family, DAY, TO);
            indices.reconcileReadAlias(
                    family,
                    indices.ordinaryBuckets(family).stream().map(Bucket::name).collect(Collectors.toSet()));
        }
        OpenSearchQueryExecutor executor = new OpenSearchQueryExecutor(client, Duration.ofSeconds(5), 2);
        analytics = new OpenSearchAnalyticsRepository(
                executor,
                new OpenSearchAttributeSearchRepository(executor, PREFIX, 100),
                new OpenSearchAttributeKeyRepository(executor, PREFIX, 100),
                PREFIX,
                projection);
        writer = new OpenSearchSpanBatchWriter(client, new NoOpWork(), PREFIX, meters);
    }

    @AfterEach
    void cleanUp() throws IOException {
        probe.reset(PREFIX);
        meters.close();
    }

    @Test
    @DisplayName("empty/nonempty criteria, definition, errors и multi-value operation groups точные")
    void exactOperationScalarAndGroups() throws IOException {
        writeTraces();
        UUID loginId = UUID.fromString("44000000-0000-0000-0000-000000000001");
        StoredOperation login = operation(loginId, "analytics.login", true, List.of(FIRST, SECOND, THIRD));
        StoredOperation other = operation(
                UUID.fromString("44000000-0000-0000-0000-000000000002"), "analytics.other", false, List.of(FIRST));
        stubProjection(List.of(login, other));
        AnalyticsWindow window = window(DAY, TO);

        assertThat(analytics.operations(window, List.of(), null)).isEqualTo(new AnalyticsAggregate(2, 1));
        assertThat(analytics.operations(window, List.of(), "analytics.login")).isEqualTo(new AnalyticsAggregate(1, 1));
        assertThat(analytics.operations(window, List.of(K1, K2), "analytics.login"))
                .isEqualTo(new AnalyticsAggregate(1, 1));
        assertThat(analytics.operations(window(DAY.plusSeconds(45), TO), List.of(), "analytics.login"))
                .isEqualTo(AnalyticsAggregate.ZERO);
        assertThat(analytics.operationGroups(window, List.of(), "analytics.login", "analytics.group"))
                .containsExactly(
                        new AnalyticsGroup("g1", 1, 1), new AnalyticsGroup("g2", 1, 1), new AnalyticsGroup("g3", 1, 1));
        assertThat(client.getAllPits().pits()).isEmpty();
    }

    @Test
    @DisplayName("реальная projection в mixed PIT не читает span/attribute docs при definitionName=null")
    void allDefinitionsUseOnlyOperationDocumentsInMixedPit() {
        writeTraces();
        OpenSearchOperationProjectionRepository real = realProjection();
        project(real, "analytics.login", "login", List.of(FIRST, SECOND, THIRD));
        project(real, "analytics.other", "other", List.of(FIRST));
        OpenSearchQueryExecutor executor = new OpenSearchQueryExecutor(client, Duration.ofSeconds(5), 2);
        analytics = new OpenSearchAnalyticsRepository(
                executor,
                new OpenSearchAttributeSearchRepository(executor, PREFIX, 100),
                new OpenSearchAttributeKeyRepository(executor, PREFIX, 100),
                PREFIX,
                real);
        AnalyticsWindow window = window(DAY, TO);

        assertThat(analytics.operations(window, List.of(), null)).isEqualTo(new AnalyticsAggregate(2, 1));
        assertThat(analytics.operations(window, List.of(K1, K2), null)).isEqualTo(new AnalyticsAggregate(2, 1));
        assertThat(analytics.operationGroups(window, List.of(K1, K2), null, "analytics.group"))
                .containsExactly(
                        new AnalyticsGroup("g1", 2, 1), new AnalyticsGroup("g2", 2, 1), new AnalyticsGroup("g3", 1, 1));
    }

    @Test
    @DisplayName("operation groups возвращают ровно 21 bucket в порядке count DESC,value")
    void operationGroupsOverflow() {
        List<StoredOperation> operations = new ArrayList<>();
        for (int index = 0; index < 21; index++) {
            TraceId traceId = TraceId.parse("%032x".formatted(index + 10));
            write(List.of(span(
                    traceId,
                    DAY.plusSeconds(index),
                    attributes()
                            .put("analytics.k1", "truncate")
                            .put("analytics.group", "t%02d".formatted(index))
                            .build())));
            operations.add(operation(
                    UUID.fromString("44000000-0000-0000-0000-%012d".formatted(index + 1)),
                    "analytics.overflow",
                    false,
                    List.of(traceId)));
        }
        stubProjection(operations);

        List<AnalyticsGroup> groups = analytics.operationGroups(
                window(DAY, TO),
                List.of(new KeyValue("analytics.k1", "truncate")),
                "analytics.overflow",
                "analytics.group");

        assertThat(groups).hasSize(21);
        assertThat(groups.getFirst().value()).isEqualTo("t00");
        assertThat(groups.getLast().value()).isEqualTo("t20");
    }

    private OpenSearchOperationProjectionRepository realProjection() {
        Map<TraceId, TraceSummary> summaries = new HashMap<>();
        summaries.put(FIRST, summary(FIRST, DAY.plusSeconds(10), 0));
        summaries.put(SECOND, summary(SECOND, DAY.plusSeconds(40), 0));
        summaries.put(THIRD, summary(THIRD, DAY.plusSeconds(50), 1));
        return new OpenSearchOperationProjectionRepository(
                client,
                new OpenSearchQueryExecutor(client, Duration.ofSeconds(5), 2),
                new MapSummaries(summaries),
                new EmptyImportant(),
                new OpenSearchLeaseRepository(client, PREFIX),
                PREFIX,
                "analytics-owner",
                Clock.fixed(DAY, ZoneOffset.UTC),
                Duration.ofSeconds(5),
                Duration.ofMinutes(1));
    }

    private void project(
            OpenSearchOperationProjectionRepository projection,
            String definitionName,
            String primaryValue,
            List<TraceId> members) {
        if (!projection.tryLock("all-definitions")) {
            throw new AssertionError("projection lease was not acquired");
        }
        BusinessOperationDefinition definition =
                new BusinessOperationDefinition(definitionName, "Analytics", List.of("analytics.k1"));
        List<Correlation> correlations = new ArrayList<>();
        for (int index = 0; index < members.size(); index++) {
            TraceId traceId = members.get(index);
            correlations.add(new Correlation(
                    traceId, new SpanId(index + 1), "analytics.k1", primaryValue, DAY.plusSeconds(index)));
        }
        projection.project(
                new BusinessOperation(definition, new TreeSet<>(members), correlations, false),
                members.getFirst(),
                DAY);
    }

    private static TraceSummary summary(TraceId traceId, Instant start, int errors) {
        return new TraceSummary(
                traceId,
                "service",
                "root",
                true,
                start,
                start.plusMillis(1),
                1,
                errors,
                new TreeSet<>(List.of("service")));
    }

    private void stubProjection(List<StoredOperation> operations) {
        when(projection.forAnalytics(any(), nullable(Instant.class), nullable(Instant.class), nullable(String.class)))
                .thenAnswer(invocation -> {
                    Instant from = invocation.getArgument(1);
                    Instant to = invocation.getArgument(2);
                    String definition = invocation.getArgument(3);
                    return operations.stream()
                            .filter(operation -> definition == null
                                    || operation.definitionName().equals(definition))
                            .filter(operation ->
                                    from == null || !operation.startedAt().isBefore(from))
                            .filter(operation ->
                                    to == null || operation.startedAt().isBefore(to))
                            .toList();
                });
    }

    private static StoredOperation operation(UUID id, String definition, boolean errors, List<TraceId> members) {
        return new StoredOperation(
                id,
                definition,
                List.of("login"),
                DAY,
                DAY.plusSeconds(60),
                errors,
                false,
                members.stream().collect(Collectors.toUnmodifiableSet()));
    }

    private void writeTraces() {
        write(List.of(
                span(
                        FIRST,
                        DAY.plusSeconds(10),
                        attributes()
                                .put("analytics.k1", "v1")
                                .put("analytics.group", "g1")
                                .build()),
                span(
                        FIRST,
                        DAY.plusSeconds(20),
                        attributes()
                                .put("analytics.k2", "v2")
                                .put("analytics.group", "g1")
                                .build()),
                errorSpan(
                        FIRST,
                        DAY.plusSeconds(30),
                        attributes().put("analytics.group", "g2").build()),
                span(
                        SECOND,
                        DAY.plusSeconds(40),
                        attributes()
                                .put("analytics.k1", "v1")
                                .put("analytics.k2", "v2")
                                .put("analytics.group", "g1")
                                .build()),
                errorSpan(
                        THIRD,
                        DAY.plusSeconds(50),
                        attributes()
                                .put("analytics.k1", "v1")
                                .put("analytics.group", "g3")
                                .build())));
    }

    private void write(List<Span> spans) {
        writer.write(aBatch().receivedAt(DAY.plus(Duration.ofMinutes(5)))
                .searchableKeys("analytics.k1", "analytics.k2", "analytics.group")
                .span(spans.getFirst(), "analytics-test")
                .build());
        if (spans.size() > 1) {
            var batch = aBatch().receivedAt(DAY.plus(Duration.ofMinutes(5)))
                    .searchableKeys("analytics.k1", "analytics.k2", "analytics.group");
            spans.subList(1, spans.size()).forEach(span -> batch.span(span, "analytics-test"));
            writer.write(batch.build());
        }
        try {
            client.indices().refresh(refresh -> refresh.index(PREFIX + "-*-read-v1"));
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot refresh analytics fixture", exception);
        }
    }

    private static Span span(
            TraceId traceId, Instant start, ru.aasmc.tracing.collector.domain.attribute.Attributes attrs) {
        return aSpan().traceId(traceId)
                .spanId(String.format("%016x", start.getEpochSecond()))
                .start(start)
                .attributes(attrs)
                .build();
    }

    private static Span errorSpan(
            TraceId traceId, Instant start, ru.aasmc.tracing.collector.domain.attribute.Attributes attrs) {
        return aSpan().traceId(traceId)
                .spanId(String.format("%016x", start.getEpochSecond()))
                .start(start)
                .attributes(attrs)
                .error()
                .build();
    }

    private static AnalyticsWindow window(Instant from, Instant to) {
        return new AnalyticsWindow(from.minus(Duration.ofMinutes(1)), from, to);
    }

    private static final class MapSummaries implements TraceSummaryRepository {
        private final Map<TraceId, TraceSummary> summaries;

        private MapSummaries(Map<TraceId, TraceSummary> summaries) {
            this.summaries = summaries;
        }

        @Override
        public List<TraceSummary> summaries(Collection<TraceId> traceIds) {
            return traceIds.stream()
                    .map(summaries::get)
                    .filter(java.util.Objects::nonNull)
                    .toList();
        }
    }

    private static final class EmptyImportant implements ImportantTraceMetadataRepository {
        @Override
        public Optional<ImportantTraceMetadata> findUnexpired(TraceId traceId, Instant now) {
            return Optional.empty();
        }

        @Override
        public Map<TraceId, ImportantTraceMetadata> unexpired(Collection<TraceId> traceIds, Instant now) {
            return Map.of();
        }
    }

    private static final class NoOpWork implements OperationWorkRequestRepository {
        @Override
        public void request(Collection<UUID> traceIds, Instant now) {}

        @Override
        public List<OperationWorkRequest> nextPending(int limit) {
            return List.of();
        }

        @Override
        public void markProcessed(OperationWorkRequest request) {}

        @Override
        public void requeueLiveTraces(Instant now) {}

        @Override
        public void deleteCompletedBefore(Instant cutoff) {}
    }
}
