package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder.aBatch;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsMetricType;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsWidget;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.opensearch.write.OpenSearchSpanBatchWriter;
import ru.aasmc.tracing.collector.persistence.AnalyticsWidgetRepository;
import ru.aasmc.tracing.collector.persistence.OperationProjectionRepository;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequest;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequestRepository;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.testmodel.domain.IdpScenario;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TestRoles;

@QueryApiIT(
        properties = {
            "tc.test.mutating-client=true",
            "tcs.business-operations.definitions[0].name=snapshot.login",
            "tcs.business-operations.definitions[0].keys[0]=" + IdpScenario.SESSION_KEY,
            "tcs.business-operations.definitions[0].keys[1]=" + IdpScenario.CODE_KEY
        })
class OpenSearchSnapshotIT {

    private static final String GROUP = "snapshot.group";
    private static final Instant DAY = Instant.parse("2040-01-01T00:00:00Z");
    private static final Instant NOW = DAY.plusSeconds(3_600);

    private final AnalyticsService analytics;
    private final BusinessOperationService operations;
    private final AnalyticsWidgetRepository widgets;
    private final SpanBatchWriter spans;
    private final SpanBatchWriter mutations;
    private final OperationProjector projector;
    private final OperationProjectionRepository projection;
    private final BusinessOperationProperties definitions;
    private final PartitionRepository partitions;
    private final OpenSearchClient openSearch;
    private final MutableClock clock;
    private @Nullable UUID widgetId;

    OpenSearchSnapshotIT(
            AnalyticsService analytics,
            BusinessOperationService operations,
            AnalyticsWidgetRepository widgets,
            SpanBatchWriter spans,
            OperationProjector projector,
            OperationProjectionRepository projection,
            BusinessOperationProperties definitions,
            PartitionRepository partitions,
            OpenSearchClient openSearch,
            MeterRegistry metrics,
            MutableClock clock) {
        this.analytics = analytics;
        this.operations = operations;
        this.widgets = widgets;
        this.spans = spans;
        this.projector = projector;
        this.projection = projection;
        this.definitions = definitions;
        this.partitions = partitions;
        this.openSearch = openSearch;
        this.mutations = new OpenSearchSpanBatchWriter(openSearch, new NoOpWorkRequests(), "tc", metrics);
        this.clock = clock;
    }

    @BeforeEach
    void setUp() {
        MutatingOpenSearchClient.reset();
        clock.setInstant(NOW);
        TestRoles.asQuery();
        ProjectionTestSupport.reset(projection, definitions);
    }

    @AfterEach
    void tearDown() {
        MutatingOpenSearchClient.reset();
        clock.reset();
        TestRoles.clear();
        if (widgetId != null) {
            widgets.delete(widgetId, 1);
            widgetId = null;
        }
    }

    @Test
    @DisplayName("analytics scalar/group/error/group-values используют один PIT и не включают запись между чтениями")
    void given_writeBetweenErrorAndGroupReads_when_analytics_then_oneSnapshotAndPitDeleted() throws Exception {
        TraceId initial = seedOperation("analytics-original", "alpha");
        AnalyticsWidget widget = new AnalyticsWidget(
                UUID.randomUUID(),
                "snapshot-groups",
                AnalyticsMetricType.TRACES,
                null,
                GROUP,
                0,
                true,
                1,
                NOW,
                NOW,
                List.of());
        widgets.insert(widget);
        widgetId = widget.id();
        MutatingOpenSearchClient.beforeValues(() -> {
            TraceId late = TestTraces.traceId();
            mutate(late, "0000000000000002", "late-session", "late-code", "beta", true);
        });

        AnalyticsResponse response = analytics.aggregate("PT1H");

        assertThat(response.results()).singleElement().satisfies(result -> {
            assertThat(result.groups()).hasSize(1);
            assertThat(result.groups().getFirst().value()).isEqualTo("alpha");
            assertThat(result.groups().getFirst().count()).isEqualTo(1);
            assertThat(result.groups().getFirst().errorCount()).isZero();
        });
        assertThat(openSearch.getAllPits().pits()).isEmpty();
        assertThat(initial).isNotNull();
    }

    @Test
    @DisplayName("operation criteria/membership/group values используют service-owned PIT, PIT удалён")
    void given_writeBetweenCriteriaAndGroupValues_when_operationAnalytics_then_oneSnapshot() throws Exception {
        TraceId traceId = seedOperation("code-original", "alpha");
        AnalyticsWidget widget = new AnalyticsWidget(
                UUID.randomUUID(),
                "snapshot-operation-groups",
                AnalyticsMetricType.OPERATIONS,
                "snapshot.login",
                GROUP,
                0,
                true,
                1,
                NOW,
                NOW,
                List.of(
                        new KeyValue(IdpScenario.SESSION_KEY, "session-original"),
                        new KeyValue(IdpScenario.CODE_KEY, "code-original")));
        widgets.insert(widget);
        widgetId = widget.id();
        MutatingOpenSearchClient.beforeValues(
                () -> mutate(traceId, "0000000000000002", "session-original", "code-original", "beta", false));

        AnalyticsResponse response = analytics.aggregate("PT1H");

        assertThat(response.results()).singleElement().satisfies(result -> {
            assertThat(result.groups()).hasSize(1);
            assertThat(result.groups().getFirst().value()).isEqualTo("alpha");
            assertThat(result.groups().getFirst().count()).isEqualTo(1);
            assertThat(result.groups().getFirst().errorCount()).isZero();
        });
        assertThat(openSearch.getAllPits().pits()).isEmpty();
    }

    @Test
    @DisplayName("summary и linking values одной operation не смешивают snapshots, PIT удалён")
    void given_writeBetweenSummaryAndLinks_when_operationView_then_oneSnapshotAndPitDeleted() throws Exception {
        TraceId traceId = seedOperation("code-original", "alpha");
        MutatingOpenSearchClient.beforeValues(
                () -> mutate(traceId, "0000000000000002", "session-late", "code-late", "beta", false));

        BusinessOperationView view =
                operations.operation("snapshot.login", new KeyValue(IdpScenario.SESSION_KEY, "session-original"));

        assertThat(view.traces()).hasSize(1);
        assertThat(view.traces().getFirst().summary().spanCount()).isEqualTo(1);
        assertThat(view.traces().getFirst().linkingValues())
                .extracting(BusinessOperationView.LinkingValue::value)
                .containsExactly("session-original", "code-original")
                .doesNotContain("session-late", "code-late");
        assertThat(openSearch.getAllPits().pits()).isEmpty();
    }

    private TraceId seedOperation(String code, String group) {
        TraceId traceId = TestTraces.traceId();
        write(traceId, "0000000000000001", "session-original", code, group, false);
        projector.runOnce();
        return traceId;
    }

    private void mutate(TraceId traceId, String spanId, String session, String code, String group, boolean error) {
        write(mutations, traceId, spanId, session, code, group, error);
        try {
            openSearch.indices().refresh(refresh -> refresh.index("tc-*-read-v1"));
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private void write(TraceId traceId, String spanId, String session, String code, String group, boolean error) {
        write(spans, traceId, spanId, session, code, group, error);
    }

    private void write(
            SpanBatchWriter writer,
            TraceId traceId,
            String spanId,
            String session,
            String code,
            String group,
            boolean error) {
        TestRoles.asIngester();
        var span = aSpan().traceId(traceId)
                .spanId(spanId)
                .start(DAY)
                .attributes(attributes()
                        .put(IdpScenario.SESSION_KEY, session)
                        .put(IdpScenario.CODE_KEY, code)
                        .put(GROUP, group)
                        .build());
        if (error) {
            span.error();
        }
        writer.write(aBatch().receivedAt(NOW)
                .searchableKeys(IdpScenario.SESSION_KEY, IdpScenario.CODE_KEY, GROUP)
                .span(span.build(), "snapshot-service")
                .build());
        TestRoles.asQuery();
    }

    private static final class NoOpWorkRequests implements OperationWorkRequestRepository {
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
