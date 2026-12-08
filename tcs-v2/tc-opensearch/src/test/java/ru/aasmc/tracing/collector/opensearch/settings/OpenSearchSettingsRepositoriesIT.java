package ru.aasmc.tracing.collector.opensearch.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.opensearch.client.opensearch.core.SearchResponse;
import org.opensearch.client.opensearch.generic.OpenSearchGenericClient;
import org.opensearch.client.opensearch.generic.Request;
import org.opensearch.client.opensearch.generic.Response;
import org.opensearch.client.transport.OpenSearchTransport;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.test.context.ContextConfiguration;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsMetricType;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsWidget;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRetention;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchSchemaProvisioner;
import ru.aasmc.tracing.testinfra.OpenSearchProbe;
import ru.aasmc.tracing.testinfra.OpenSearchTestContextInitializer;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;
import ru.aasmc.tracing.testinfra.it.OpenSearchTestApplication;
import tools.jackson.databind.JsonNode;

@TcIntegrationTest
@ContextConfiguration(classes = OpenSearchTestApplication.class, initializers = OpenSearchTestContextInitializer.class)
class OpenSearchSettingsRepositoriesIT {

    private static final String PREFIX = "tc-test-os-settings";
    private static final Instant CREATED = Instant.parse("2042-01-01T00:00:00.123456789Z");
    private static final UUID RULE_ID = UUID.fromString("52000000-0000-0000-0000-000000000001");
    private static final UUID SECOND_RULE_ID = UUID.fromString("52000000-0000-0000-0000-000000000002");
    private static final UUID WIDGET_ID = UUID.fromString("52000000-0000-0000-0000-000000000003");
    private static final List<KeyValue> CRITERIA =
            List.of(new KeyValue("client_id", "web"), new KeyValue("env", "prod"));

    private final OpenSearchClient client;
    private final OpenSearchTransport transport;
    private final OpenSearchProbe probe;
    private OpenSearchQueryExecutor executor;
    private OpenSearchImportantRuleRepository rules;
    private OpenSearchAnalyticsWidgetRepository widgets;

    OpenSearchSettingsRepositoriesIT(OpenSearchClient client, OpenSearchTransport transport) {
        this.client = client;
        this.transport = transport;
        probe = new OpenSearchProbe(client);
    }

    @BeforeEach
    void setUp() throws IOException {
        probe.reset(PREFIX);
        new OpenSearchSchemaProvisioner(client, PREFIX, Clock.fixed(CREATED, ZoneOffset.UTC)).provision();
        executor = new OpenSearchQueryExecutor(client, Duration.ofSeconds(5), 2);
        rules = new OpenSearchImportantRuleRepository(client, executor, PREFIX, 1);
        widgets = new OpenSearchAnalyticsWidgetRepository(client, executor, PREFIX, 2);
    }

    @AfterEach
    void cleanUp() throws IOException {
        probe.reset(PREFIX);
    }

    @Test
    @DisplayName("правило хранится одним документом с наносекундами, порядком критериев и refresh=wait_for")
    void ruleRoundTripAndDuplicateCreate() throws IOException {
        ImportantTraceRule initial = rule(RULE_ID, "a-rule", 1, CRITERIA, true);
        rules.insert(initial);

        assertThat(rules.findById(RULE_ID)).contains(initial);
        assertThat(rules.findAll()).containsExactly(initial);
        JsonNode source = client.get(
                        get -> get.index(PREFIX + "-settings-v1")
                                .id("important_rule:" + RULE_ID)
                                .realtime(true),
                        JsonNode.class)
                .source();
        assertThat(source.get("kind").stringValue()).isEqualTo("important_rule");
        assertThat(source.get("created_at").stringValue()).isEqualTo(CREATED.toString());
        assertThat(source.get("criteria")).hasSize(2);
        assertThat(source.get("criteria").get(0).get("position").intValue()).isZero();
        assertThat(source.get("criteria").get(1).get("position").intValue()).isOne();
        assertThat(source.get("criteria").get(0).get("key").stringValue()).isEqualTo("client_id");
        assertThatThrownBy(() -> rules.insert(initial)).isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    @DisplayName("stale/missing update и delete правила возвращают false, а конкурентный CAS допускает одного")
    void ruleVersionAndConcurrentCas() {
        ImportantTraceRule initial = rule(RULE_ID, "a-rule", 1, CRITERIA, true);
        rules.insert(initial);
        assertThat(rules.update(rule(RULE_ID, "stale", 3, CRITERIA, true), 2)).isFalse();
        assertThat(rules.delete(RULE_ID, 2)).isFalse();
        assertThat(rules.update(rule(SECOND_RULE_ID, "missing", 2, CRITERIA, true), 1))
                .isFalse();
        assertThat(rules.delete(SECOND_RULE_ID, 1)).isFalse();

        List<Boolean> updates = concurrently(
                () -> rules.update(rule(RULE_ID, "first", 2, CRITERIA.reversed(), false), 1),
                () -> rules.update(rule(RULE_ID, "second", 2, CRITERIA, true), 1));
        assertThat(updates).containsExactlyInAnyOrder(true, false);
        ImportantTraceRule current = rules.findById(RULE_ID).orElseThrow();
        assertThat(current.version()).isEqualTo(2);

        ImportantTraceRule updated = rule(RULE_ID, current.name(), 3, current.criteria(), current.enabled());
        List<Boolean> updateAndDelete = concurrently(() -> rules.update(updated, 2), () -> rules.delete(RULE_ID, 2));
        assertThat(updateAndDelete).containsExactlyInAnyOrder(true, false);
    }

    @Test
    @DisplayName("виджет сохраняет nullable поля и точный порядок критериев, stale версии не перезаписывают его")
    void widgetRoundTripAndVersions() {
        AnalyticsWidget initial = widget(1, CRITERIA);
        widgets.insert(initial);
        assertThat(widgets.findById(WIDGET_ID)).contains(initial);
        assertThat(widgets.findAll()).containsExactly(initial);

        AnalyticsWidget updated = widget(2, CRITERIA.reversed());
        assertThatThrownBy(() -> widgets.insert(initial)).isInstanceOf(DuplicateKeyException.class);
        assertThat(widgets.update(updated, 1)).isTrue();
        assertThat(widgets.findAll()).containsExactly(updated);
        assertThat(widgets.update(widget(3, CRITERIA), 1)).isFalse();
        assertThat(widgets.delete(WIDGET_ID, 1)).isFalse();
        assertThat(widgets.delete(WIDGET_ID, 2)).isTrue();
        assertThat(widgets.findById(WIDGET_ID)).isEmpty();
    }

    @Test
    @DisplayName("ошибка транспорта update не маскируется под version conflict")
    void transportFailureIsNotVersionConflict() {
        ImportantTraceRule initial = rule(RULE_ID, "a-rule", 1, CRITERIA, true);
        rules.insert(initial);
        FailingUpdateClient failing = new FailingUpdateClient(transport, client);
        OpenSearchImportantRuleRepository failingRules =
                new OpenSearchImportantRuleRepository(failing, executor, PREFIX);
        failing.failUpdates();

        assertThatThrownBy(() -> failingRules.update(rule(RULE_ID, "changed", 2, CRITERIA, true), 1))
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageContaining("PUT")
                .hasStackTraceContaining("injected settings update failure");
    }

    @Test
    @DisplayName("отсутствие settings index является storage failure, а не missing document или stale version")
    void missingIndexIsStorageFailure() throws IOException {
        rules.insert(rule(RULE_ID, "a-rule", 1, CRITERIA, true));
        client.indices().delete(delete -> delete.index(PREFIX + "-settings-v1"));

        assertThatThrownBy(() -> rules.update(rule(RULE_ID, "changed", 2, CRITERIA, true), 1))
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageContaining("index is missing")
                .hasStackTraceContaining("index_not_found_exception");
        assertThatThrownBy(() -> rules.findById(RULE_ID))
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageContaining("index is missing");
    }

    @Test
    @DisplayName("mutation между search_after страницами не попадает в текущий PIT snapshot")
    void mutationDuringPitLoadKeepsSnapshot() {
        ImportantTraceRule first = rule(RULE_ID, "a-rule", 1, CRITERIA, true);
        ImportantTraceRule second = rule(SECOND_RULE_ID, "b-rule", 1, CRITERIA.reversed(), true);
        rules.insert(first);
        rules.insert(second);
        MutatingSearchClient mutating = new MutatingSearchClient(transport);
        OpenSearchImportantRuleRepository snapshotRules = new OpenSearchImportantRuleRepository(
                mutating, new OpenSearchQueryExecutor(mutating, Duration.ofSeconds(5), 2), PREFIX, 1);
        mutating.onFirstSearch(() -> {
            if (!rules.update(rule(SECOND_RULE_ID, "b-rule", 2, CRITERIA, false), 1)) {
                throw new AssertionError("fixture update lost the CAS race");
            }
        });

        List<ImportantTraceRule> snapshot = snapshotRules.loadSnapshot();

        assertThat(snapshot).containsExactly(first, second);
        assertThat(snapshot.get(1).criteria()).containsExactlyElementsOf(CRITERIA.reversed());
        assertThat(rules.findById(SECOND_RULE_ID)).hasValueSatisfying(rule -> {
            assertThat(rule.version()).isEqualTo(2);
            assertThat(rule.enabled()).isFalse();
        });
    }

    private static ImportantTraceRule rule(
            UUID id, String name, long version, List<KeyValue> criteria, boolean enabled) {
        return new ImportantTraceRule(
                id,
                name,
                new ImportantTraceRetention(Duration.ofHours(24)),
                enabled,
                version,
                CREATED,
                CREATED.plusNanos(version - 1),
                criteria);
    }

    private static AnalyticsWidget widget(long version, List<KeyValue> criteria) {
        return new AnalyticsWidget(
                WIDGET_ID,
                "Traces",
                AnalyticsMetricType.TRACES,
                null,
                null,
                0,
                true,
                version,
                CREATED,
                CREATED.plusNanos(version - 1),
                criteria);
    }

    private static List<Boolean> concurrently(Callable<Boolean> first, Callable<Boolean> second) {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Boolean>> futures = new ArrayList<>();
            for (Callable<Boolean> action : List.of(first, second)) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return action.call();
                }));
            }
            ready.await();
            start.countDown();
            List<Boolean> result = new ArrayList<>();
            for (Future<Boolean> future : futures) {
                result.add(future.get());
            }
            return result;
        } catch (Exception exception) {
            throw new AssertionError("concurrent settings action failed", exception);
        } finally {
            pool.shutdownNow();
        }
    }

    private static final class FailingUpdateClient extends OpenSearchClient {
        private final OpenSearchTransport transport;
        private final OpenSearchGenericClient delegate;
        private final AtomicBoolean fail = new AtomicBoolean();

        private FailingUpdateClient(OpenSearchTransport transport, OpenSearchClient client) {
            super(transport);
            this.transport = transport;
            delegate = client.generic();
        }

        private void failUpdates() {
            fail.set(true);
        }

        @Override
        public OpenSearchGenericClient generic() {
            return new OpenSearchGenericClient(transport) {
                @Override
                public Response execute(Request request) throws IOException {
                    if (fail.get()
                            && request.getMethod().equals("PUT")
                            && request.getEndpoint().contains("/_doc/")) {
                        throw new IOException("injected settings update failure");
                    }
                    return delegate.execute(request);
                }
            };
        }
    }

    private static final class MutatingSearchClient extends OpenSearchClient {
        private final AtomicBoolean armed = new AtomicBoolean();
        private Runnable mutation = () -> {};

        private MutatingSearchClient(OpenSearchTransport transport) {
            super(transport);
        }

        private void onFirstSearch(Runnable action) {
            mutation = action;
            armed.set(true);
        }

        @Override
        public <TDocument> SearchResponse<TDocument> search(SearchRequest request, Class<TDocument> documentType)
                throws IOException {
            SearchResponse<TDocument> response = super.search(request, documentType);
            if (armed.compareAndSet(true, false)) {
                mutation.run();
            }
            return response;
        }
    }
}
