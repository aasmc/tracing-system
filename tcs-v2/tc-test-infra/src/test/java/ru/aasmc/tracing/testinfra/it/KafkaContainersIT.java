package ru.aasmc.tracing.testinfra.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaAdmin;
import ru.aasmc.tracing.testinfra.KafkaProbe;
import ru.aasmc.tracing.testinfra.KafkaTopicsFixture;
import ru.aasmc.tracing.testinfra.TcContainers;
import ru.aasmc.tracing.testinfra.TestIds;

@InfraIT
class KafkaContainersIT {

    private final KafkaAdmin kafkaAdmin;

    KafkaContainersIT(KafkaAdmin kafkaAdmin) {
        this.kafkaAdmin = kafkaAdmin;
    }

    @Test
    @DisplayName("кластер доступен со своим фиксированным id, и контекст указывает на него")
    void given_cluster_when_describing_then_reachableAndContextConnected() throws Exception {
        assertThat(clusterId(TcContainers.kafka().getBootstrapServers())).isEqualTo(TcContainers.TCS_CLUSTER_ID);
        assertThat(kafkaAdmin.getConfigurationProperties().get(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG))
                .asString()
                .contains(TcContainers.kafka().getBootstrapServers().replace("PLAINTEXT://", ""));
    }

    @Test
    @DisplayName("автосоздание топиков выключено: запись в неизвестный топик падает и ничего не создаёт")
    void given_autoCreateDisabled_when_producingToUnknownTopic_then_failsAndNoTopic() {
        String unknown = TestIds.topic("unknown");
        KafkaProbe probe = KafkaProbe.tcs();

        try (KafkaProducer<byte[], byte[]> producer =
                probe.producer(Map.of(ProducerConfig.MAX_BLOCK_MS_CONFIG, 3_000))) {
            assertThatThrownBy(() -> producer.send(new ProducerRecord<>(unknown, new byte[] {1}))
                            .get(10, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(TimeoutException.class)
                    .hasMessageContaining("not present in metadata");
        }
        assertThat(KafkaTopicsFixture.tcs().listTopics()).doesNotContain(unknown);
    }

    @Test
    @DisplayName(
            "KafkaTopicsFixture идемпотентно создаёт стандартные топики; KafkaProbe гоняет запись с заголовками туда-обратно")
    void given_fixture_when_creatingTopics_then_topicsExistAndRecordsRoundTrip() {
        KafkaTopicsFixture.tcs().createStandardTopics().createStandardTopics(); // идемпотентно
        String topic = TestIds.topic("round-trip");
        KafkaTopicsFixture.tcs().createTopic(topic, 2);

        assertThat(KafkaTopicsFixture.tcs().listTopics())
                .contains(KafkaTopicsFixture.OTLP_TRACES, KafkaTopicsFixture.OTLP_TRACES_DLQ, topic);

        KafkaProbe.tcs()
                .send(
                        topic,
                        "k".getBytes(StandardCharsets.UTF_8),
                        new byte[] {0x0a, 0x00},
                        List.of(new RecordHeader(
                                "tcs-searchable-attribute", "user_id".getBytes(StandardCharsets.UTF_8))));

        List<ConsumerRecord<byte[], byte[]>> records =
                KafkaProbe.tcs().readFromBeginning(topic, 1, Duration.ofSeconds(30));
        assertThat(records).hasSize(1);
        assertThat(records.getFirst().value()).containsExactly(0x0a, 0x00);
        assertThat(new String(
                        records.getFirst()
                                .headers()
                                .lastHeader("tcs-searchable-attribute")
                                .value(),
                        StandardCharsets.UTF_8))
                .isEqualTo("user_id");
    }

    private static String clusterId(String bootstrapServers) throws Exception {
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers))) {
            return admin.describeCluster().clusterId().get(30, TimeUnit.SECONDS);
        }
    }
}
