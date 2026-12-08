package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.Conflicts;
import org.opensearch.client.opensearch._types.Refresh;
import org.opensearch.client.opensearch._types.WaitForActiveShards;
import org.springframework.test.context.TestPropertySource;
import ru.aasmc.tracing.collector.ingest.partition.OpenSearchIndexMaintainer;
import ru.aasmc.tracing.collector.opensearch.schema.IndexNames;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.OpenSearchProbe;

/** Проверяет настоящий scheduled OpenSearch maintenance без прямого вызова {@link OpenSearchIndexMaintainer#runOnce}. */
@IngesterIT
@TestPropertySource(
        properties = {
            "tcs.ingest.topic=otlp-traces-m07",
            "spring.kafka.consumer.group-id=tc-ingester-m07",
            "tcs.retention.maintenance-interval=2s"
        })
class SchedulerIT {

    private static final Duration WIDTH = Duration.ofMinutes(10);

    static {
        MessagingITSupport.createTopic("otlp-traces-m07");
    }

    private final OpenSearchClient client;
    private final OpenSearchProbe probe;
    private final MutableClock clock;
    private final MeterRegistry registry;

    SchedulerIT(OpenSearchClient client, MutableClock clock, MeterRegistry registry) {
        this.client = client;
        this.probe = new OpenSearchProbe(client);
        this.clock = clock;
        this.registry = registry;
    }

    @AfterEach
    void freezeScheduler() {
        clock.setInstant(Instant.parse("2000-01-01T00:00:00Z"));
    }

    @Test
    @DisplayName("Тик удаляет просроченные buckets трёх families и создаёт новое покрытие после движения часов")
    void given_shortInterval_when_clockAdvances_then_scheduledRunCreatesAndDrops() {
        resetLease();
        Instant t0 = Instant.ofEpochSecond(Instant.now().getEpochSecond() / 600 * 600)
                .minus(Duration.ofHours(2));
        clock.setInstant(t0);
        double spanDroppedBefore = droppedCount("span");
        double attributeDroppedBefore = droppedCount("attribute");
        double resourceDroppedBefore = droppedCount("resource");
        Instant old = t0.minus(Duration.ofHours(2));
        for (String family : new String[] {"span", "attribute", "resource"}) {
            createBucket(family, old);
            createBucket(family, old.plus(WIDTH));
        }

        Awaitility.await().atMost(MessagingITSupport.AWAIT).untilAsserted(() -> {
            for (String family : new String[] {"span", "attribute", "resource"}) {
                assertThat(probe.indexExists(bucket(family, old))).isFalse();
                assertThat(probe.indexExists(bucket(family, old.plus(WIDTH)))).isFalse();
                assertThat(probe.indexExists(bucket(family, t0))).isTrue();
                assertThat(probe.aliasExists(bucket(family, t0), "tc-" + family + "-read-v1"))
                        .isTrue();
            }
        });

        assertThat(droppedCount("span")).isEqualTo(spanDroppedBefore + 2);
        assertThat(droppedCount("attribute")).isEqualTo(attributeDroppedBefore + 2);
        assertThat(droppedCount("resource")).isEqualTo(resourceDroppedBefore + 2);
        assertThat(registry.find("tcs.partitions.ahead").gauge()).isNotNull();
        assertThat(registry.find("tcs.partitions.ahead").gauge().value()).isPositive();

        Instant advanced = Instant.parse("2043-06-01T12:00:00Z");
        clock.setInstant(advanced);
        Instant coveredPoint = advanced.plus(Duration.ofMinutes(29));
        Awaitility.await()
                .atMost(MessagingITSupport.AWAIT)
                .untilAsserted(() -> assertThat(probe.indexExists(bucket("span", coveredPoint)))
                        .isTrue());
    }

    private void resetLease() {
        try {
            client.deleteByQuery(delete -> delete.index("tc-lease-v1")
                    .query(query -> query.matchAll(all -> all))
                    .conflicts(Conflicts.Abort)
                    .refresh(Refresh.True));
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private void createBucket(String family, Instant instant) {
        String index = bucket(family, instant);
        try {
            if (!probe.indexExists(index)) {
                client.indices()
                        .create(c -> c.index(index).waitForActiveShards(WaitForActiveShards.of(w -> w.count(1))));
            }
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private static String bucket(String family, Instant instant) {
        return IndexNames.bucket("tc-" + family + "-v1-", instant).name();
    }

    private double droppedCount(String family) {
        Counter counter = registry.find("tcs.partitions.dropped")
                .tag("family", family)
                .tag("backend", "opensearch")
                .counter();
        return counter == null ? 0.0 : counter.count();
    }
}
