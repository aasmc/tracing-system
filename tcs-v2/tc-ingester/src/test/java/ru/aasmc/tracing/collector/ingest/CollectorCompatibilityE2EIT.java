package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;
import ru.aasmc.tracing.collector.testmodel.ingest.OtlpRecords;
import ru.aasmc.tracing.testinfra.TcContainers;

/**
 * Совместимость с официальным OpenTelemetry Collector (01 §3.2): настоящий контейнер
 * {@code otel/opentelemetry-collector-contrib} с {@code kafkareceiver} в кодировке {@code otlp_proto} читает
 * топик {@code otlp-traces} общего брокера и декодирует запись, произведённую настоящим экспортёром
 * стартера. Коллектор подключается к Kafka по общей E2E-сети ({@link TcContainers#e2eNetwork()}), конфиг
 * передаётся в контейнер без временных файлов на хосте, ожидания ограничены по времени, контейнер
 * останавливается в {@code finally}.
 */
@IngesterIT
class CollectorCompatibilityE2EIT {

    /** Закреплённый официальный образ: {@code kafkareceiver} входит только в contrib-дистрибутив. */
    private static final String COLLECTOR_IMAGE = "otel/opentelemetry-collector-contrib:0.166.0";

    private static final String TOPIC = "otlp-traces";
    private static final String TRACE_ID = "aa070000000000000000000000000001";
    private static final String SPAN_ID = "aa07000000000001";

    static {
        MessagingITSupport.createTopic(TOPIC);
    }

    @Test
    @DisplayName("Collector с kafkareceiver/otlp_proto декодирует запись стартера без ошибок протокола")
    void given_starterRecordInTopic_when_collectorConsumes_then_spanDecodedWithoutErrors() {
        Instant now = Instant.now();
        // настоящие OTLP/protobuf-байты стартера: ключ — идентификатор трейса, заголовок поискового ключа
        ConsumerRecord<String, byte[]> record = OtlpRecords.singleSpan(
                TRACE_ID, SPAN_ID, now.minusSeconds(30), now, Map.of("e2e.key", "e2e-value"), List.of("e2e.key"));
        MessagingITSupport.produce(TOPIC, record);

        // группа уникальна на прогон: иначе закоммиченное смещение прошлого запуска не дало бы перечитать запись.
        // Тип компонента в 0.166.0 — «kafka»: апстрим переименовал тип kafkareceiver, пакет и конфигурация
        // (traces.topics/traces.encoding) прежние
        String config = """
                receivers:
                  kafka:
                    brokers: ["%s"]
                    client_id: tcs-collector-e2e
                    group_id: tcs-collector-e2e-%s
                    initial_offset: earliest
                    traces:
                      topics: [%s]
                      encoding: otlp_proto
                exporters:
                  debug:
                    verbosity: detailed
                service:
                  pipelines:
                    traces:
                      receivers: [kafka]
                      exporters: [debug]
                """.formatted(TcContainers.kafkaE2eBootstrapServers(), UUID.randomUUID(), TOPIC);
        GenericContainer<?> collector = new GenericContainer<>(DockerImageName.parse(COLLECTOR_IMAGE))
                .withNetwork(TcContainers.e2eNetwork())
                .withCopyToContainer(Transferable.of(config), "/etc/otelcol-contrib/config.yaml")
                .withCommand("--config=/etc/otelcol-contrib/config.yaml")
                .waitingFor(Wait.forLogMessage(".*Everything is ready.*", 1).withStartupTimeout(Duration.ofMinutes(5)));
        try {
            collector.start();

            // detailed-verbosity debug-экспортёр печатает каждый декодированный спан
            Awaitility.await()
                    .atMost(Duration.ofMinutes(2))
                    .untilAsserted(() -> assertThat(collector.getLogs()).contains(TRACE_ID));
            String logs = collector.getLogs();
            assertThat(logs).contains(SPAN_ID).contains("op-" + SPAN_ID).contains("test-service");

            // ни один consumer/processor/exporter не должен был залогировать ошибку или панику
            assertThat(logs.lines()
                            .filter(CollectorCompatibilityE2EIT::isErrorLine)
                            .toList())
                    .as("ошибки в логах коллектора")
                    .isEmpty();
        } finally {
            collector.stop();
        }
    }

    /** Строка журнала коллектора с уровнем error/fatal/panic (консольный формат zap: уровень между табуляциями). */
    private static boolean isErrorLine(String line) {
        return line.contains("\terror\t")
                || line.contains("\tfatal\t")
                || line.contains("\tpanic\t")
                || line.contains("\tdpanic\t");
    }
}
