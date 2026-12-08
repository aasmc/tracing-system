package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.hc.core5.http.HttpHost;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.awaitility.Awaitility;
import org.opensearch.client.json.jackson3.JacksonJsonpMapper;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.transport.httpclient5.ApacheHttpClient5TransportBuilder;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.testinfra.JdbcProbe;
import ru.aasmc.tracing.testinfra.KafkaProbe;
import ru.aasmc.tracing.testinfra.KafkaTopicsFixture;
import ru.aasmc.tracing.testinfra.TcContainers;

/**
 * Общие помощники M-тестов: отправка записей в топик теста, ограниченные ожидания строк и смещений. Никаких
 * фиксированных пауз — только опрос с дедлайном и внятным сообщением при истечении.
 */
final class MessagingITSupport {

    static final Duration AWAIT = Duration.ofSeconds(30);

    private MessagingITSupport() {}

    /** Создаёт топик до старта контекста (автосоздание на брокере выключено). */
    static void createTopic(String topic) {
        KafkaTopicsFixture.tcs().createTopic(topic, KafkaTopicsFixture.TEST_PARTITIONS);
    }

    /** Отправляет запись (ключ, значение, заголовки, метка времени) в топик теста и возвращает метаданные. */
    static RecordMetadata produce(String topic, ConsumerRecord<String, byte[]> record) {
        List<Header> headers = new ArrayList<>();
        record.headers().forEach(headers::add);
        return KafkaProbe.tcs().send(topic, record.key(), record.value(), headers, record.timestamp());
    }

    /** Ждёт, пока строка спана появится в базе. */
    static void awaitSpanRow(String traceIdHex) {
        UUID traceId = DomainIds.traceId(traceIdHex).toUuid();
        Awaitility.await()
                .atMost(AWAIT)
                .untilAsserted(() -> assertThat(spanCount(traceId)).isEqualTo(1));
    }

    /** Ждёт строку спана в JDBC role-contract fixture, не обращаясь к OpenSearch. */
    static void awaitJdbcSpanRow(String traceIdHex) {
        UUID traceId = DomainIds.traceId(traceIdHex).toUuid();
        JdbcProbe probe = JdbcProbe.superuser();
        Awaitility.await()
                .atMost(AWAIT)
                .untilAsserted(() -> assertThat(probe.spanCount(traceId)).isEqualTo(1));
    }

    /** Считает ordinary spans через тот же read alias и делает ожидание refresh детерминированным. */
    static long spanCount(UUID traceId) {
        return OpenSearchHolder.PROBE.count("span", traceId);
    }

    private static final class OpenSearchHolder {
        private static final ImportantOpenSearchProbe PROBE = new ImportantOpenSearchProbe(
                new OpenSearchClient(ApacheHttpClient5TransportBuilder.builder(HttpHost.create(
                                URI.create(TcContainers.openSearch().getHttpHostAddress())))
                        .setMapper(new JacksonJsonpMapper())
                        .build()));
    }

    /**
     * Ждёт, пока группа зафиксирует смещения за каждой отправленной записью. Партиции без записей смещений не
     * фиксируют, поэтому ждать все партиции топика нельзя.
     */
    static void awaitCommittedOffsets(String group, String topic, List<RecordMetadata> produced) {
        Awaitility.await().atMost(AWAIT).untilAsserted(() -> {
            Map<TopicPartition, OffsetAndMetadata> committed = KafkaProbe.tcs().committedOffsets(group, topic);
            for (RecordMetadata metadata : produced) {
                OffsetAndMetadata offset = committed.get(new TopicPartition(topic, metadata.partition()));
                assertThat(offset)
                        .as("committed offset of partition %s", metadata.partition())
                        .isNotNull();
                assertThat(offset.offset()).isGreaterThan(metadata.offset());
            }
        });
    }
}
