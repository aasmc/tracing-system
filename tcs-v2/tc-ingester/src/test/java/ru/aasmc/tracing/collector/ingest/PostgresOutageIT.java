package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.dockerjava.api.DockerClient;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.DockerClientFactory;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.collector.testmodel.ingest.OtlpRecords;
import ru.aasmc.tracing.testinfra.JdbcProbe;
import ru.aasmc.tracing.testinfra.KafkaProbe;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TcContainers;
import ru.aasmc.tracing.testinfra.TestRoles;

/**
 * Недоступная база: контейнер PostgreSQL ставится на паузу, консьюмер не может записать пакет — смещения не
 * фиксируются, лаг растёт, обработчик ошибок повторяет. После снятия паузы пакет записывается ровно один раз.
 * Пауза всегда снимается в {@code finally}, чтобы не задеть другие контексты общего контейнера.
 */
@IngesterIT
@TestPropertySource(
        properties = {
            "tcs.ingest.topic=otlp-traces-m04",
            "spring.kafka.consumer.group-id=tc-ingester-m04",
            "tc.test.jdbc-writer=true"
        })
class PostgresOutageIT {

    private static final String TOPIC = "otlp-traces-m04";
    private static final String GROUP = "tc-ingester-m04";

    static {
        MessagingITSupport.createTopic(TOPIC);
    }

    private final MutableClock clock;
    private final MeterRegistry registry;

    PostgresOutageIT(MutableClock clock, MeterRegistry registry) {
        this.clock = clock;
        this.registry = registry;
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
    @DisplayName(
            "пока база на паузе, смещения не фиксируются, а опрос метрик отдаёт нулевой запас; после снятия паузы пакет записан ровно один раз")
    void given_postgresPaused_when_recordsProduced_then_noCommitThenExactlyOnceAfterResume() {
        Instant now = Instant.now();
        ConsumerRecord<String, byte[]> record = OtlpRecords.singleSpan(
                "aa040000000000000000000000000001", "aa04000000000001", now.minusSeconds(30), now, Map.of(), List.of());
        DockerClient docker = DockerClientFactory.instance().client();
        String postgresId = TcContainers.postgres().getContainerId();
        RecordMetadata produced;

        docker.pauseContainerCmd(postgresId).exec();
        try {
            produced = MessagingITSupport.produce(TOPIC, record);
            // отрицательная проверка ограничена по времени: за это окно смещения не должны зафиксироваться
            Awaitility.await()
                    .during(Duration.ofSeconds(5))
                    .atMost(Duration.ofSeconds(15))
                    .untilAsserted(() -> assertThat(KafkaProbe.tcs().committedOffsets(GROUP, TOPIC))
                            .isEmpty());
            // лаг растёт: в топике есть записи, а зафиксированных смещений нет
            assertThat(KafkaProbe.tcs().endOffsets(TOPIC).values()).anyMatch(end -> end > 0);
            // опрос метрик не падает вместе с базой: запрос покрытия обрывается по таймауту пула,
            // и gauge отдаёт нулевой запас, а не исключение
            assertThat(registry.get("tcs.partitions.ahead")
                            .tag("backend", "jdbc")
                            .gauge()
                            .value())
                    .isZero();
        } finally {
            docker.unpauseContainerCmd(postgresId).exec();
        }

        MessagingITSupport.awaitJdbcSpanRow("aa040000000000000000000000000001");
        MessagingITSupport.awaitCommittedOffsets(GROUP, TOPIC, List.of(produced));
        assertThat(JdbcProbe.superuser()
                        .spanCount(DomainIds.traceId("aa040000000000000000000000000001")
                                .toUuid()))
                .isEqualTo(1);
    }
}
