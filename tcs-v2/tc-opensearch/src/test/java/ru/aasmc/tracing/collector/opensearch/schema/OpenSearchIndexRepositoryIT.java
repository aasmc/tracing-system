package ru.aasmc.tracing.collector.opensearch.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.springframework.test.context.ContextConfiguration;
import ru.aasmc.tracing.collector.opensearch.operation.OpenSearchLeaseRepository;
import ru.aasmc.tracing.collector.opensearch.operation.OpenSearchLeaseRepository.Lease;
import ru.aasmc.tracing.collector.opensearch.schema.IndexNames.Bucket;
import ru.aasmc.tracing.testinfra.OpenSearchProbe;
import ru.aasmc.tracing.testinfra.OpenSearchTestContextInitializer;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;
import ru.aasmc.tracing.testinfra.it.OpenSearchTestApplication;

@TcIntegrationTest
@ContextConfiguration(classes = OpenSearchTestApplication.class, initializers = OpenSearchTestContextInitializer.class)
class OpenSearchIndexRepositoryIT {

    private static final String OWNER = "tc-test-os-index-repo";
    private static final Instant NOW = Instant.parse("2038-02-01T00:05:00Z");

    private final OpenSearchClient client;
    private final OpenSearchProbe probe;
    private final OpenSearchIndexRepository repository;
    private final OpenSearchLeaseRepository leases;

    OpenSearchIndexRepositoryIT(OpenSearchClient client) {
        this.client = client;
        this.probe = new OpenSearchProbe(client);
        repository = new OpenSearchIndexRepository(client, OWNER);
        leases = new OpenSearchLeaseRepository(client, OWNER);
    }

    @BeforeEach
    void provision() throws IOException {
        probe.reset(OWNER);
        new OpenSearchSchemaProvisioner(client, OWNER, Clock.fixed(NOW, ZoneOffset.UTC)).provision();
    }

    @AfterEach
    void cleanup() throws IOException {
        probe.reset(OWNER);
    }

    @Test
    @DisplayName("Ensure включает upper coverage point, aliases атомарно reconciled, повтор не создаёт дублей")
    void given_futureCoveragePoint_when_ensuredTwice_then_bucketAndAliasExist() throws IOException {
        Instant until = NOW.plus(Duration.ofMinutes(30));
        repository.ensureBuckets("span", NOW.minus(Duration.ofHours(1)), until);
        repository.ensureBuckets("span", NOW.minus(Duration.ofHours(1)), until);
        Bucket covered = IndexNames.bucket(OWNER + "-span-v1-", until);
        repository.reconcileReadAlias("span", Set.of(covered.name()));

        assertThat(probe.indexExists(covered.name())).isTrue();
        assertThat(probe.aliasExists(covered.name(), OWNER + "-span-read-v1")).isTrue();
        assertThat(repository.ordinaryBuckets("span")).contains(covered);
        assertThat(repository.coveredUntil(List.of("span"))).contains(covered.upperBound());
    }

    @Test
    @DisplayName("Fencing token монотонен, чужой активный lease не перезаписывается, старый token не удаляет bucket")
    void given_leaseTakeoverAfterExpiry_when_oldOwnerValidates_then_deleteIsStopped() throws IOException {
        Instant expiry = NOW.plus(Duration.ofMinutes(5));
        Lease first = leases.acquire(
                        OpenSearchIndexRepository.ORDINARY_LEASE_NAME, "owner-a", NOW, Duration.ofMinutes(5))
                .orElseThrow();
        Lease renewed = leases.acquire(
                        OpenSearchIndexRepository.ORDINARY_LEASE_NAME, "owner-a", NOW, Duration.ofMinutes(5))
                .orElseThrow();
        assertThat(first.fencingToken()).isEqualTo(1);
        assertThat(renewed.fencingToken()).isEqualTo(2);
        assertThat(leases.acquire(OpenSearchIndexRepository.ORDINARY_LEASE_NAME, "owner-b", NOW, Duration.ofMinutes(5)))
                .isEmpty();

        repository.ensureBuckets("span", NOW, NOW);
        Bucket bucket = IndexNames.bucket(OWNER + "-span-v1-", NOW);
        Lease takeover = leases.acquire(
                        OpenSearchIndexRepository.ORDINARY_LEASE_NAME, "owner-b", expiry, Duration.ofMinutes(5))
                .orElseThrow();
        assertThat(takeover.fencingToken()).isEqualTo(3);
        assertThatThrownBy(() -> leases.validate(renewed, expiry))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("lease lost");
        assertThat(probe.indexExists(bucket.name())).isTrue();

        leases.validate(takeover, expiry);
        assertThat(repository.deleteBucket(bucket)).isTrue();
        assertThat(repository.deleteBucket(bucket)).isFalse();
    }
}
