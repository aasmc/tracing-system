package ru.aasmc.tracing.collector.opensearch.operation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.springframework.test.context.ContextConfiguration;
import ru.aasmc.tracing.collector.opensearch.operation.OpenSearchLeaseRepository.Lease;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchSchemaProvisioner;
import ru.aasmc.tracing.testinfra.OpenSearchProbe;
import ru.aasmc.tracing.testinfra.OpenSearchTestContextInitializer;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;
import ru.aasmc.tracing.testinfra.it.OpenSearchTestApplication;

@TcIntegrationTest
@ContextConfiguration(classes = OpenSearchTestApplication.class, initializers = OpenSearchTestContextInitializer.class)
class OpenSearchLeaseRepositoryIT {

    private static final String PREFIX = "tc-test-os-lease";
    private static final String NAME = "operation-projection";
    private static final Instant NOW = Instant.parse("2043-01-01T00:00:00Z");

    private final OpenSearchClient client;
    private final OpenSearchProbe probe;
    private OpenSearchLeaseRepository leases;

    OpenSearchLeaseRepositoryIT(OpenSearchClient client) {
        this.client = client;
        probe = new OpenSearchProbe(client);
    }

    @BeforeEach
    void setUp() throws IOException {
        probe.reset(PREFIX);
        new OpenSearchSchemaProvisioner(client, PREFIX, Clock.fixed(NOW, ZoneOffset.UTC)).provision();
        leases = new OpenSearchLeaseRepository(client, PREFIX);
    }

    @AfterEach
    void cleanUp() throws IOException {
        probe.reset(PREFIX);
    }

    @Test
    @DisplayName("acquire/renew/release выдают монотонный fencing token и отклоняют старый owner")
    void acquireRenewRelease() {
        Lease first =
                leases.acquire(NAME, "owner-a", NOW, Duration.ofSeconds(5)).orElseThrow();
        Lease renewed =
                leases.renew(first, NOW.plusSeconds(1), Duration.ofSeconds(5)).orElseThrow();
        assertThat(first.fencingToken()).isEqualTo(1);
        assertThat(renewed.fencingToken()).isEqualTo(2);
        assertThat(leases.acquire(NAME, "owner-b", NOW, Duration.ofSeconds(5))).isEmpty();
        assertThat(leases.release(first, NOW)).isFalse();
        leases.validate(renewed, NOW.plusSeconds(2));
        assertThat(leases.release(renewed, NOW.plusSeconds(2))).isTrue();
        assertThat(leases.current(NAME, "owner-a", NOW.plusSeconds(2))).isEmpty();

        Lease reacquired = leases.acquire(NAME, "owner-a", NOW.plusSeconds(3), Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(reacquired.fencingToken()).isGreaterThan(renewed.fencingToken());
        assertThat(reacquired.fencingToken()).isEqualTo(3);
        assertThatThrownBy(() -> leases.validate(renewed, NOW.plusSeconds(3)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("lease lost");
        leases.validate(reacquired, NOW.plusSeconds(3));
    }

    @Test
    @DisplayName("два scheduler после expiry получают одного winner, старый token не проходит validate")
    void twoSchedulersAndTakeover() {
        Lease initial =
                leases.acquire(NAME, "owner-a", NOW, Duration.ofSeconds(1)).orElseThrow();
        Instant afterExpiry = NOW.plusSeconds(2);
        List<Optional<Lease>> acquired = concurrently(
                () -> leases.acquire(NAME, "owner-a", afterExpiry, Duration.ofSeconds(5)),
                () -> leases.acquire(NAME, "owner-b", afterExpiry, Duration.ofSeconds(5)));

        assertThat(acquired).hasSize(2);
        assertThat(acquired.stream().filter(Optional::isPresent)).hasSize(1);
        Lease winner = acquired.stream().flatMap(Optional::stream).findFirst().orElseThrow();
        assertThat(winner.fencingToken()).isEqualTo(2);
        Lease stale = new Lease(initial.name(), initial.owner(), initial.fencingToken(), initial.expiresAt());
        assertThatThrownBy(() -> leases.validate(stale, afterExpiry))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("lease lost");
        leases.validate(winner, afterExpiry);
    }

    @Test
    @DisplayName("после долгой stop-the-world паузы старый owner не продлевает и не освобождает новый lease")
    void longStopTheWorldCannotRestoreOldOwner() {
        Lease old = leases.acquire(NAME, "owner-a", NOW, Duration.ofSeconds(1)).orElseThrow();
        Instant resumed = NOW.plusSeconds(10);
        Lease current =
                leases.acquire(NAME, "owner-b", resumed, Duration.ofSeconds(5)).orElseThrow();

        assertThat(leases.renew(old, resumed, Duration.ofSeconds(5))).isEmpty();
        assertThat(leases.release(old, resumed)).isFalse();
        assertThatThrownBy(() -> leases.validate(old, resumed))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("lease lost");
        assertThat(leases.release(current, resumed)).isTrue();
    }

    private static <T> List<T> concurrently(Callable<T> first, Callable<T> second) {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> action : List.of(first, second)) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return action.call();
                }));
            }
            ready.await();
            start.countDown();
            List<T> result = new ArrayList<>();
            for (Future<T> future : futures) {
                result.add(future.get());
            }
            return result;
        } catch (Exception exception) {
            throw new AssertionError("concurrent lease acquisition failed", exception);
        } finally {
            pool.shutdownNow();
        }
    }
}
