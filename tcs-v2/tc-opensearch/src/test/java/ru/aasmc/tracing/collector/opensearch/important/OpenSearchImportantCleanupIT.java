package ru.aasmc.tracing.collector.opensearch.important;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.aasmc.tracing.collector.opensearch.important.OpenSearchImportantFixture.NOW;
import static ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder.aBatch;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.transport.OpenSearchTransport;
import org.springframework.test.context.ContextConfiguration;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.ImportantTraceCopy;
import ru.aasmc.tracing.collector.persistence.ImportantTraceWriter.TraceStats;
import ru.aasmc.tracing.collector.persistence.IngestBatch;
import ru.aasmc.tracing.testinfra.OpenSearchTestContextInitializer;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;
import ru.aasmc.tracing.testinfra.it.OpenSearchTestApplication;

@TcIntegrationTest
@ContextConfiguration(classes = OpenSearchTestApplication.class, initializers = OpenSearchTestContextInitializer.class)
class OpenSearchImportantCleanupIT {

    private static final TraceId TRACE = TraceId.parse("53000000000000000000000000000001");
    private static final UUID RULE = UUID.fromString("53000000-0000-0000-0000-000000000001");

    private final OpenSearchClient client;
    private final OpenSearchTransport transport;
    private OpenSearchImportantFixture fixture;

    OpenSearchImportantCleanupIT(OpenSearchClient client, OpenSearchTransport transport) {
        this.client = client;
        this.transport = transport;
    }

    @BeforeEach
    void setUp() throws Exception {
        fixture = new OpenSearchImportantFixture(client, "tc-test-os-important-cleanup");
    }

    @AfterEach
    void cleanUp() throws Exception {
        fixture.close();
    }

    @ParameterizedTest(name = "сбой и повтор cleanup после {0}")
    @ValueSource(strings = {"important-attribute", "important-span", "important-resource"})
    void failureAfterEachChildFamily(String family) throws Exception {
        seed(NOW.minusSeconds(1));
        fixture.deleteIndex(family);

        assertThatThrownBy(() -> fixture.maintenance.deleteExpired(NOW, 10)).isInstanceOf(RuntimeException.class);
        assertThat(fixture.registry(TRACE).get("state").stringValue()).isEqualTo("DELETING");

        fixture.provision();
        assertThat(fixture.maintenance.deleteExpired(NOW, 10)).isOne();
        assertThat(fixture.maintenance.deleteExpired(NOW, 10)).isZero();
        assertThat(fixture.count("important-registry", TRACE)).isZero();
        assertThat(fixture.count("important-attribute", TRACE)).isZero();
        assertThat(fixture.count("important-span", TRACE)).isZero();
        assertThat(fixture.count("important-resource", TRACE)).isZero();
    }

    @Test
    @DisplayName("сбой после children перед registry оставляет DELETING и повтор удаляет registry последним")
    void failureBeforeRegistryDelete() throws Exception {
        seed(NOW.minusSeconds(1));
        FailingDeleteOpenSearchClient failing = new FailingDeleteOpenSearchClient(transport, client, fixture.prefix);
        OpenSearchImportantTraceMaintenanceRepository maintenance =
                new OpenSearchImportantTraceMaintenanceRepository(failing, fixture.prefix);
        failing.failRegistryDelete();

        assertThatThrownBy(() -> maintenance.deleteExpired(NOW, 10)).isInstanceOf(UncheckedIOException.class);
        assertThat(fixture.registry(TRACE).get("state").stringValue()).isEqualTo("DELETING");
        assertThat(fixture.count("important-attribute", TRACE)).isZero();
        assertThat(fixture.count("important-span", TRACE)).isZero();
        assertThat(fixture.count("important-resource", TRACE)).isZero();
        assertThat(fixture.count("important-registry", TRACE)).isOne();

        failing.allowRegistryDelete();
        assertThat(maintenance.deleteExpired(NOW, 10)).isOne();
        assertThat(fixture.count("important-registry", TRACE)).isZero();
    }

    @Test
    @DisplayName("новый LIVE вместо удалённого DELETING не может быть удалён прежним cleanup")
    void recreatedLiveRegistrySurvivesFinalDelete() throws Exception {
        seed(NOW.minusSeconds(1));
        FailingDeleteOpenSearchClient mutating = new FailingDeleteOpenSearchClient(transport, client, fixture.prefix);
        OpenSearchImportantTraceMaintenanceRepository maintenance =
                new OpenSearchImportantTraceMaintenanceRepository(mutating, fixture.prefix);
        mutating.recreateLiveBeforeRegistryDelete();

        assertThatThrownBy(() -> maintenance.deleteExpired(NOW, 10))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("changed before final deletion");
        assertThat(fixture.registry(TRACE).get("state").stringValue()).isEqualTo("LIVE");
        assertThat(fixture.count("important-registry", TRACE)).isOne();
    }

    @Test
    @DisplayName("повторный backfill идемпотентен, а сокращённый ordinary+important retention удаляет копию")
    void repeatedBackfillAndShortRetention() throws Exception {
        fixture.write(batch());
        List<KeyValue> criteria = List.of(new KeyValue("client_id", "shared"), new KeyValue("env", "prod"));
        List<UUID> ids = fixture.writer.findMatchingTraceIds(criteria, new UUID(0, 0), 10);
        TraceStats stats = fixture.writer.findTraceStats(ids).get(TRACE.toUuid());
        ImportantTraceCopy copy = new ImportantTraceCopy(
                TRACE.toUuid(),
                stats.firstReceivedAt(),
                stats.lastReceivedAt(),
                stats.hasErrors(),
                List.of(new ImportantTraceCopy.RuleMatch(RULE, "backfill", NOW.plusSeconds(30))));

        assertThat(ids).containsExactly(TRACE.toUuid());
        assertThat(fixture.writer.copyImportant(List.of(copy), NOW).spansCopied())
                .isOne();
        assertThat(fixture.writer.copyImportant(List.of(copy), NOW).spansCopied())
                .isZero();
        fixture.refreshImportant();
        fixture.dropOrdinary(TRACE);
        assertThat(fixture.reader.spans(TRACE, 10)).hasSize(1);

        assertThat(fixture.maintenance.deleteExpired(NOW.plusSeconds(31), 10)).isOne();
        assertThat(fixture.maintenance.deleteExpired(NOW.plusSeconds(31), 10)).isZero();
        assertThat(fixture.count("important-registry", TRACE)).isZero();
        assertThat(fixture.count("important-span", TRACE)).isZero();
    }

    private void seed(Instant expiresAt) throws Exception {
        fixture.write(batch());
        fixture.writer.copyImportant(
                List.of(new ImportantTraceCopy(
                        TRACE.toUuid(),
                        NOW,
                        NOW,
                        false,
                        List.of(new ImportantTraceCopy.RuleMatch(RULE, "cleanup", expiresAt)))),
                NOW);
        fixture.refreshImportant();
    }

    private static IngestBatch batch() {
        return aBatch().receivedAt(NOW)
                .searchableKeys("client_id", "env")
                .span(
                        aSpan().traceId(TRACE)
                                .spanId("5300000000000001")
                                .start(OpenSearchImportantFixture.DAY)
                                .attributes(attributes()
                                        .put("client_id", "shared")
                                        .put("env", "prod")
                                        .build())
                                .build(),
                        "important-service")
                .build();
    }
}
