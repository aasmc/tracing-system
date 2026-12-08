package ru.aasmc.tracing.collector.opensearch.operation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.springframework.test.context.ContextConfiguration;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.opensearch.operation.OpenSearchLeaseRepository.Lease;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchSchemaProvisioner;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequest;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.OpenSearchProbe;
import ru.aasmc.tracing.testinfra.OpenSearchTestContextInitializer;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;
import ru.aasmc.tracing.testinfra.it.OpenSearchTestApplication;

@TcIntegrationTest
@ContextConfiguration(classes = OpenSearchTestApplication.class, initializers = OpenSearchTestContextInitializer.class)
class OpenSearchOperationWorkRequestRepositoryIT {

    private static final String PREFIX = "tc-test-os-work";
    private static final Instant NOW = Instant.parse("2043-01-01T00:00:00Z");
    private static final TraceId FIRST = TraceId.parse("00000000000000000000000000000001");
    private static final TraceId SECOND = TraceId.parse("00000000000000000000000000000002");

    private final OpenSearchClient client;
    private final OpenSearchProbe probe;
    private final MutableClock clock = new MutableClock(NOW);
    private OpenSearchLeaseRepository leases;
    private OpenSearchOperationWorkRequestRepository work;

    OpenSearchOperationWorkRequestRepositoryIT(OpenSearchClient client) {
        this.client = client;
        probe = new OpenSearchProbe(client);
    }

    @BeforeEach
    void setUp() throws IOException {
        probe.reset(PREFIX);
        clock.setInstant(NOW);
        new OpenSearchSchemaProvisioner(client, PREFIX, Clock.fixed(NOW, ZoneOffset.UTC)).provision();
        OpenSearchQueryExecutor executor = new OpenSearchQueryExecutor(client, Duration.ofSeconds(5), 2);
        leases = new OpenSearchLeaseRepository(client, PREFIX);
        work = new OpenSearchOperationWorkRequestRepository(client, executor, leases, PREFIX, "owner-a", clock);
    }

    @AfterEach
    void cleanUp() throws IOException {
        probe.reset(PREFIX);
    }

    @Test
    @DisplayName("concurrent request не закрывается stale markProcessed, replay после processed создаёт новую версию")
    void versionedPendingAndReplay() {
        work.request(List.of(SECOND.toUuid(), FIRST.toUuid()), NOW);
        List<OperationWorkRequest> sorted = work.nextPending(2);
        assertThat(sorted).extracting(OperationWorkRequest::traceId).containsExactly(FIRST, SECOND);
        OperationWorkRequest captured = sorted.getFirst();

        work.request(List.of(FIRST.toUuid()), NOW.plusSeconds(1));
        leases.acquire(
                OpenSearchOperationWorkRequestRepository.PROJECTION_LEASE_NAME, "owner-a", NOW, Duration.ofSeconds(5));
        work.markProcessed(captured);
        OperationWorkRequest pending = work.nextPending(2).getFirst();
        assertThat(pending.traceId()).isEqualTo(FIRST);
        assertThat(pending.requestVersion()).isEqualTo(2);

        work.markProcessed(pending);
        work.markProcessed(pending);
        assertThat(work.nextPending(10))
                .extracting(OperationWorkRequest::traceId)
                .containsExactly(SECOND);

        work.request(List.of(FIRST.toUuid()), NOW.plusSeconds(2));
        assertThat(work.nextPending(10))
                .extracting(OperationWorkRequest::traceId)
                .containsExactly(FIRST, SECOND);
    }

    @Test
    @DisplayName("старый scheduler после stop-the-world не закрывает работу нового fencing owner")
    void staleOwnerCannotMarkProcessed() {
        work.request(List.of(FIRST.toUuid()), NOW);
        OperationWorkRequest captured = work.nextPending(1).getFirst();
        Lease old = leases.acquire(
                        OpenSearchOperationWorkRequestRepository.PROJECTION_LEASE_NAME,
                        "owner-a",
                        NOW,
                        Duration.ofSeconds(1))
                .orElseThrow();
        clock.setInstant(NOW.plusSeconds(10));
        leases.acquire(
                        OpenSearchOperationWorkRequestRepository.PROJECTION_LEASE_NAME,
                        "owner-b",
                        clock.instant(),
                        Duration.ofSeconds(5))
                .orElseThrow();

        assertThatThrownBy(() -> work.markProcessed(captured))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("lease lost");
        assertThat(work.nextPending(1).getFirst().requestVersion()).isEqualTo(1);
        assertThat(old.fencingToken()).isEqualTo(1);

        OpenSearchOperationWorkRequestRepository newOwner = new OpenSearchOperationWorkRequestRepository(
                client,
                new OpenSearchQueryExecutor(client, Duration.ofSeconds(5), 1),
                leases,
                PREFIX,
                "owner-b",
                clock);
        newOwner.markProcessed(captured);
        assertThat(work.nextPending(10)).isEmpty();
    }

    @Test
    @DisplayName("completed cleanup удаляет только закрытую старую работу")
    void completedCleanup() {
        work.request(List.of(FIRST.toUuid(), SECOND.toUuid()), NOW);
        leases.acquire(
                OpenSearchOperationWorkRequestRepository.PROJECTION_LEASE_NAME, "owner-a", NOW, Duration.ofSeconds(5));
        work.markProcessed(work.nextPending(1).getFirst());

        work.deleteCompletedBefore(NOW.plusSeconds(1));

        assertThat(work.nextPending(10))
                .extracting(OperationWorkRequest::traceId)
                .containsExactly(SECOND);
    }
}
