package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.springframework.test.context.TestPropertySource;
import ru.aasmc.tracing.collector.opensearch.schema.IndexNames;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.collector.testmodel.ingest.OtlpRecords;
import ru.aasmc.tracing.testinfra.JdbcProbe;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.OpenSearchProbe;
import ru.aasmc.tracing.testinfra.TestRoles;

/**
 * Бакеты вокруг текущего момента удалены вручную: вставка падает с {@code BulkFailure}, слушатель создаёт
 * buckets через {@code ensureNow()}, обработчик ошибок повторяет пакет — запись появляется ровно один раз.
 * Пакет здесь заведомо обрабатывается дважды (неудачная попытка и повтор), поэтому тест же сторожит
 * транзакционную семантику метрик: бизнес-счётчики растут на один, а не на два.
 */
@IngesterIT
@TestPropertySource(properties = {"tcs.ingest.topic=otlp-traces-m05", "spring.kafka.consumer.group-id=tc-ingester-m05"})
class MissingPartitionIT {

    private static final String TOPIC = "otlp-traces-m05";
    private static final String GROUP = "tc-ingester-m05";

    static {
        MessagingITSupport.createTopic(TOPIC);
    }

    private final JdbcProbe probe = JdbcProbe.superuser();
    private final MutableClock clock;
    private final MeterRegistry registry;
    private final OpenSearchClient client;
    private final OpenSearchProbe openSearch;

    MissingPartitionIT(MutableClock clock, MeterRegistry registry, OpenSearchClient client) {
        this.clock = clock;
        this.registry = registry;
        this.client = client;
        openSearch = new OpenSearchProbe(client);
    }

    @BeforeEach
    void realClockAndIngesterRole() {
        clock.reset();
        TestRoles.asIngester();
    }

    @AfterEach
    void clearRole() {
        TestRoles.clear();
    }

    @Test
    @DisplayName("удалённые вручную партиции пересоздаются слушателем, пакет записывается и считается без дубликатов")
    void given_partitionsDropped_when_recordConsumed_then_recreatedAndWrittenOnce() throws Exception {
        Instant now = Instant.now();
        // стартовый прогон создал buckets вокруг «сейчас»; удаляем их, как это сделал бы оператор
        for (String family : List.of("span", "attribute")) {
            String index = IndexNames.bucket("tc-" + family + "-v1-", now).name();
            try {
                if (openSearch.indexExists(index)) {
                    client.indices().delete(delete -> delete.index(index));
                }
            } catch (IOException exception) {
                throw new UncheckedIOException(exception);
            }
        }
        ConsumerRecord<String, byte[]> record = OtlpRecords.singleSpan(
                "aa050000000000000000000000000001", "aa05000000000001", now.minusSeconds(30), now, Map.of(), List.of());
        double acceptedBefore = counterValue("tcs.ingest.records", "accepted");
        double spansBefore = counterValue("tcs.ingest.spans", null);

        RecordMetadata metadata = MessagingITSupport.produce(TOPIC, record);

        MessagingITSupport.awaitSpanRow("aa050000000000000000000000000001");
        MessagingITSupport.awaitCommittedOffsets(GROUP, TOPIC, List.of(metadata));
        assertThat(MessagingITSupport.spanCount(
                        DomainIds.traceId("aa050000000000000000000000000001").toUuid()))
                .isEqualTo(1);
        // buckets пересозданы и покрывают время записи
        assertThat(openSearch.indexExists(IndexNames.bucket("tc-span-v1-", now).name()))
                .isTrue();

        // первая попытка пакета упала с BulkFailure и откатилась: счётчики выросли ровно на один успешный прогон
        assertThat(counterValue("tcs.ingest.records", "accepted")).isEqualTo(acceptedBefore + 1);
        assertThat(counterValue("tcs.ingest.spans", null)).isEqualTo(spansBefore + 1);
    }

    private double counterValue(String name, String outcome) {
        Counter counter = outcome == null
                ? registry.find(name).counter()
                : registry.find(name).tag("outcome", outcome).counter();
        return counter == null ? 0.0 : counter.count();
    }
}
