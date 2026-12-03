package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;
import org.springframework.test.context.TestPropertySource;
import ru.aasmc.tracing.collector.testmodel.ingest.OtlpRecords;
import ru.aasmc.tracing.testinfra.KafkaProbe;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TestRoles;

/**
 * Самотрассировка запрещена: конфигурация выключает экспорт OTLP самого ingester'а, и за время работы
 * слушателя и планировщика в {@code otlp-traces} не попадает ничего, кроме записей фикстур.
 */
@IngesterIT
@TestPropertySource(properties = {"tcs.ingest.topic=otlp-traces-m08", "spring.kafka.consumer.group-id=tc-ingester-m08"})
class SelfTracingIT {

    private static final String TOPIC = "otlp-traces-m08";

    static {
        MessagingITSupport.createTopic(TOPIC);
    }

    private final Environment environment;
    private final MutableClock clock;

    SelfTracingIT(Environment environment, MutableClock clock) {
        this.environment = environment;
        this.clock = clock;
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
    @DisplayName("экспорт OTLP самого ingester'а выключен конфигурацией")
    void given_productionConfiguration_when_checked_then_selfOtlpExportDisabled() {
        assertThat(environment.getProperty("management.tracing.export.otlp.enabled"))
                .isEqualTo("false");
    }

    @Test
    @DisplayName("за время приёма записи в топике — только записи фикстур, TCS сам ничего не производит")
    void given_listenerRan_when_topicRead_then_onlyFixtureRecords() {
        Instant now = Instant.now();
        RecordMetadata metadata = MessagingITSupport.produce(
                TOPIC,
                OtlpRecords.singleSpan(
                        "aa080000000000000000000000000001",
                        "aa08000000000001",
                        now.minusSeconds(30),
                        now,
                        Map.of(),
                        List.of()));
        MessagingITSupport.awaitSpanRow("aa080000000000000000000000000001");
        MessagingITSupport.awaitCommittedOffsets("tc-ingester-m08", TOPIC, List.of(metadata));

        // читаем с запасом: если бы TCS производил сам, записей стало бы больше одной
        List<ConsumerRecord<byte[], byte[]>> records =
                KafkaProbe.tcs().readFromBeginning(TOPIC, 2, Duration.ofSeconds(5));
        assertThat(records).hasSize(1);
    }
}
