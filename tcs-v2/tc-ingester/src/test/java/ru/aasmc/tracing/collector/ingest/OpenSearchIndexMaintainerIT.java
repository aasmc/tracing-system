package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.Refresh;
import org.springframework.test.context.ContextConfiguration;
import ru.aasmc.tracing.collector.domain.retention.RetentionWindow;
import ru.aasmc.tracing.collector.ingest.partition.OpenSearchIndexMaintainer;
import ru.aasmc.tracing.collector.opensearch.operation.OpenSearchLeaseRepository;
import ru.aasmc.tracing.collector.opensearch.schema.IndexNames;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchIndexRepository;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchSchemaProvisioner;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.OpenSearchProbe;
import ru.aasmc.tracing.testinfra.OpenSearchTestContextInitializer;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;
import ru.aasmc.tracing.testinfra.it.OpenSearchTestApplication;

@TcIntegrationTest
@ContextConfiguration(classes = OpenSearchTestApplication.class, initializers = OpenSearchTestContextInitializer.class)
class OpenSearchIndexMaintainerIT {

    private static final String OWNER = "tc-test-os-maintenance";
    private static final Instant NOW = Instant.parse("2038-03-01T00:05:00Z");
    private static final RetentionWindow WINDOW = new RetentionWindow(
            Duration.ofHours(1), Duration.ofMinutes(10), Duration.ofMinutes(30), Duration.ZERO, Duration.ofMinutes(5));

    private final OpenSearchClient client;
    private final OpenSearchProbe probe;
    private final MutableClock clock = new MutableClock(NOW);
    private final OpenSearchIndexRepository repository;
    private final OpenSearchLeaseRepository leases;
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private OpenSearchIndexMaintainer maintainer;

    OpenSearchIndexMaintainerIT(OpenSearchClient client) {
        this.client = client;
        this.probe = new OpenSearchProbe(client);
        repository = new OpenSearchIndexRepository(client, OWNER);
        leases = new OpenSearchLeaseRepository(client, OWNER);
    }

    @BeforeEach
    void provision() throws IOException {
        probe.reset(OWNER);
        maintainer = new OpenSearchIndexMaintainer(
                new OpenSearchSchemaProvisioner(client, OWNER, clock),
                repository,
                leases,
                WINDOW,
                clock,
                registry,
                "maintenance-owner",
                Duration.ofMinutes(5));
    }

    @AfterEach
    void cleanup() throws IOException {
        probe.reset(OWNER);
        registry.close();
    }

    @Test
    @DisplayName("Maintenance покрывает future point и включает новые concrete buckets в read aliases")
    void given_futureCoverageRequirement_when_runOnce_then_allFamiliesCoveredAndReadable() throws IOException {
        assertThat(maintainer.runOnce()).isTrue();
        Instant coveredPoint = NOW.plus(Duration.ofMinutes(29));
        for (String family : new String[] {"span", "attribute", "resource"}) {
            String index = bucket(family, coveredPoint);
            assertThat(probe.indexExists(index)).isTrue();
            assertThat(probe.aliasExists(index, OWNER + "-" + family + "-read-v1"))
                    .isTrue();
        }
        assertThat(registry.get("tcs.partitions.ahead").gauge().value()).isPositive();
    }

    @Test
    @DisplayName("Bucket, заканчивающийся точно на drop boundary, удалён; следующий и permanent indices сохранены")
    void given_exactDropBoundary_when_runOnce_then_onlyExpiredBucketsDeleted() throws IOException {
        Instant boundary = WINDOW.dropBoundary(NOW);
        Instant expired = boundary.minus(Duration.ofMinutes(10));
        for (String family : new String[] {"span", "attribute", "resource"}) {
            repository.ensureBuckets(family, expired, expired);
            repository.ensureBuckets(family, boundary, boundary);
        }
        indexSpan(bucket("span", expired), "expired-document");
        indexSpan(bucket("span", boundary), "retained-document");

        assertThat(maintainer.runOnce()).isTrue();

        for (String family : new String[] {"span", "attribute", "resource"}) {
            assertThat(probe.indexExists(bucket(family, expired))).isFalse();
            assertThat(probe.indexExists(bucket(family, boundary))).isTrue();
            assertThat(probe.aliasExists(bucket(family, boundary), OWNER + "-" + family + "-read-v1"))
                    .isTrue();
        }
        assertThat(probe.indexExists(OWNER + "-important-span-v1")).isTrue();
        assertThat(probe.indexExists(OWNER + "-settings-v1")).isTrue();
        assertThat(probe.indexExists(OWNER + "-operation-work-v1")).isTrue();
        assertThat(probe.indexExists(OWNER + "-lease-v1")).isTrue();
        assertThat(probe.count(bucket("span", boundary))).isEqualTo(1);
    }

    @Test
    @DisplayName("Частично удалённая тройка families и повторный cycle безопасны, expired bucket не воскрешается")
    void given_oneFamilyAlreadyDeleted_when_maintenanceRepeated_then_remainingDeletedWithoutRecreation()
            throws IOException {
        Instant boundary = WINDOW.dropBoundary(NOW);
        Instant expired = boundary.minus(Duration.ofMinutes(10));
        for (String family : new String[] {"span", "attribute", "resource"}) {
            repository.ensureBuckets(family, expired, expired);
        }
        repository.deleteBucket(IndexNames.parseBucket(OWNER + "-attribute-v1-", bucket("attribute", expired)));

        assertThat(maintainer.runOnce()).isTrue();
        assertThat(maintainer.runOnce()).isTrue();
        assertThat(maintainer.ensureNow()).isTrue();

        for (String family : new String[] {"span", "attribute", "resource"}) {
            assertThat(probe.indexExists(bucket(family, expired))).isFalse();
            assertThat(probe.aliasExists(bucket(family, expired), OWNER + "-" + family + "-read-v1"))
                    .isFalse();
        }
        assertThat(dropped("span")).isEqualTo(1);
        assertThat(dropped("attribute")).isZero();
        assertThat(dropped("resource")).isEqualTo(1);
    }

    @Test
    @DisplayName("Чужой активный lease пропускает destructive шаг и оставляет expired concrete index нетронутым")
    void given_activeForeignLease_when_runOnce_then_expiredBucketSurvives() throws IOException {
        Instant boundary = WINDOW.dropBoundary(NOW);
        Instant expired = boundary.minus(Duration.ofMinutes(10));
        repository.ensureBuckets("span", expired, expired);
        maintainer.ensureNow();
        leases.acquire(OpenSearchIndexRepository.ORDINARY_LEASE_NAME, "foreign-owner", NOW, Duration.ofMinutes(5));

        assertThat(maintainer.runOnce()).isFalse();
        assertThat(probe.indexExists(bucket("span", expired))).isTrue();
        assertThat(dropped("span")).isZero();
    }

    private void indexSpan(String index, String id) throws IOException {
        client.index(i -> i.index(index)
                .id(id)
                .routing("aa090000000000000000000000000001")
                .document(Map.of(
                        "schema_version", 1,
                        "content_hash", id,
                        "trace_id", "aa090000000000000000000000000001",
                        "span_id", "aa09000000000001",
                        "resource_hash", "aa090000000000ff"))
                .refresh(Refresh.True));
    }

    private double dropped(String family) {
        var counter = registry.find("tcs.partitions.dropped")
                .tag("family", family)
                .tag("backend", "opensearch")
                .counter();
        return counter == null ? 0.0 : counter.count();
    }

    private static String bucket(String family, Instant instant) {
        return IndexNames.bucket(OWNER + "-" + family + "-v1-", instant).name();
    }
}
