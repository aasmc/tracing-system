package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.search.Search;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.header.Header;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.collector.testmodel.ingest.InvalidRecords;
import ru.aasmc.tracing.collector.testmodel.ingest.OtlpRecords;
import ru.aasmc.tracing.testinfra.JdbcProbe;
import ru.aasmc.tracing.testinfra.KafkaProbe;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TestRoles;

/**
 * Приём через настоящий слушатель: записи топика становятся строками, смещения фиксируются после них,
 * отравленная запись уходит в настоящую мёртвую очередь, потребление продолжается. Свой топик и группа —
 * записи других тестов сюда не попадают. Записывающая замена мёртвой очереди выключена: публикует боевой
 * {@code KafkaDeadLetterPublisher}.
 */
@IngesterIT
@TestPropertySource(
        properties = {
            "tcs.ingest.topic=otlp-traces-m01",
            "tcs.ingest.dead-letter-topic=otlp-traces-m01.dlq",
            "spring.kafka.consumer.group-id=tc-ingester-m01",
            "tc.test.recording-dlq=false",
            "tc.test.jdbc-writer=true"
        })
class OtlpRecordListenerIT {

    private static final String TOPIC = "otlp-traces-m01";
    private static final String DLQ_TOPIC = "otlp-traces-m01.dlq";
    private static final String GROUP = "tc-ingester-m01";

    static {
        MessagingITSupport.createTopic(TOPIC);
        MessagingITSupport.createTopic(DLQ_TOPIC);
    }

    private final JdbcProbe probe = JdbcProbe.superuser();
    private final MeterRegistry registry;
    private final MutableClock clock;
    private final AsyncRoleProbe roleProbe;

    OtlpRecordListenerIT(MeterRegistry registry, MutableClock clock, AsyncRoleProbe roleProbe) {
        this.registry = registry;
        this.clock = clock;
        this.roleProbe = roleProbe;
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
    @DisplayName("записи топика становятся строками, а смещения фиксируются после того, как строки уже есть")
    void given_recordsInTopic_when_consumed_then_rowsBeforeCommittedOffsets() {
        Instant now = Instant.now();
        ConsumerRecord<String, byte[]> first = OtlpRecords.singleSpan(
                "aa010000000000000000000000000001",
                "aa01000000000001",
                now.minusSeconds(30),
                now,
                Map.of("m01.key", "v1"),
                List.of("m01.key"));
        ConsumerRecord<String, byte[]> second = OtlpRecords.singleSpan(
                "aa010000000000000000000000000002", "aa01000000000002", now.minusSeconds(20), now, Map.of(), List.of());
        double acceptedBefore = counterValue("tcs.ingest.records", "accepted");
        double spansBefore = counterValue("tcs.ingest.spans", null);
        double attributesBefore = counterValue("tcs.ingest.attributes", null);

        RecordMetadata firstMetadata = MessagingITSupport.produce(TOPIC, first);
        RecordMetadata secondMetadata = MessagingITSupport.produce(TOPIC, second);

        MessagingITSupport.awaitJdbcSpanRow("aa010000000000000000000000000001");
        MessagingITSupport.awaitJdbcSpanRow("aa010000000000000000000000000002");
        MessagingITSupport.awaitCommittedOffsets(GROUP, TOPIC, List.of(firstMetadata, secondMetadata));
        // смещения уже зафиксированы — строки обязаны существовать без дополнительного ожидания
        assertThat(probe.spanCount(id("aa010000000000000000000000000001"))).isEqualTo(1);
        assertThat(probe.spanCount(id("aa010000000000000000000000000002"))).isEqualTo(1);

        assertThat(counterValue("tcs.ingest.records", "accepted")).isEqualTo(acceptedBefore + 2);
        assertThat(counterValue("tcs.ingest.spans", null)).isEqualTo(spansBefore + 2);
        assertThat(counterValue("tcs.ingest.attributes", null)).isEqualTo(attributesBefore + 1);

        // записи спанов в этом контексте делает только слушатель: его потоки (…-C-N) работают под боевой
        // ролью, а не под суперпользователем контейнера
        assertThat(roleProbe.entries())
                .filteredOn(entry -> entry.thread().contains("-C-"))
                .isNotEmpty()
                .allSatisfy(entry -> {
                    assertThat(entry.currentUser()).isEqualTo("tc_ingester");
                    assertThat(entry.currentRole()).isEqualTo("tc_ingester");
                });
    }

    @Test
    @DisplayName("таймер длительности пакета и распределение размера пакета регистрируются приёмом")
    void given_consumedBatch_when_metricsChecked_then_batchTimerAndSizeExist() {
        Instant now = Instant.now();
        MessagingITSupport.produce(
                TOPIC,
                OtlpRecords.singleSpan(
                        "aa010000000000000000000000000003",
                        "aa01000000000003",
                        now.minusSeconds(30),
                        now,
                        Map.of(),
                        List.of()));
        MessagingITSupport.awaitJdbcSpanRow("aa010000000000000000000000000003");

        assertThat(registry.find("tcs.ingest.batch.duration").timer()).isNotNull();
        assertThat(registry.find("tcs.ingest.batch.size").summary()).isNotNull();
    }

    @Test
    @DisplayName("ключ записи, не совпадающий с идентификатором трейса, считается в метрике, но запись принимается")
    void given_keyMismatch_when_consumed_then_countedAndStored() {
        Instant now = Instant.now();
        ConsumerRecord<String, byte[]> mismatched = OtlpRecords.singleSpan(
                "aa010000000000000000000000000004", "aa01000000000004", now.minusSeconds(30), now, Map.of(), List.of());
        double mismatchesBefore = counterValue("tcs.ingest.key.mismatch", null);

        // ключ намеренно чужой: идентификаторы берутся из полезной нагрузки
        KafkaProbe.tcs().send(TOPIC, "ff0100000000000000000000000000ff", mismatched.value(), List.of());

        MessagingITSupport.awaitJdbcSpanRow("aa010000000000000000000000000004");
        assertThat(counterValue("tcs.ingest.key.mismatch", null)).isEqualTo(mismatchesBefore + 1);
    }

    @Test
    @DisplayName("поисковое значение длиннее предела не индексируется и считается в метрике")
    void given_tooLongSearchableValue_when_consumed_then_notIndexedAndCounted() {
        Instant now = Instant.now();
        String longValue = "x".repeat(300);
        ConsumerRecord<String, byte[]> record = OtlpRecords.singleSpan(
                "aa010000000000000000000000000005",
                "aa01000000000005",
                now.minusSeconds(30),
                now,
                Map.of("m01.long", longValue),
                List.of("m01.long"));
        double tooLongBefore = counterValue("tcs.ingest.attributes.too.long", null);

        MessagingITSupport.produce(TOPIC, record);

        MessagingITSupport.awaitJdbcSpanRow("aa010000000000000000000000000005");
        assertThat(probe.attributeRows(id("aa010000000000000000000000000005"))).isEmpty();
        assertThat(counterValue("tcs.ingest.attributes.too.long", null)).isEqualTo(tooLongBefore + 1);
    }

    @Test
    @DisplayName("отравленная запись уходит в настоящую мёртвую очередь с исходными байтами и заголовками")
    void given_poisonRecord_when_consumed_then_realDeadLetterWithHeaders() {
        Instant now = Instant.now();
        // метка записи фикстуры фиксирована и стара: с ней запись ушла бы в просроченные, а не в мёртвую очередь
        ConsumerRecord<String, byte[]> poison =
                OtlpRecords.withTimestamp(InvalidRecords.garbageBytes().record(), now.toEpochMilli());
        ConsumerRecord<String, byte[]> valid = OtlpRecords.singleSpan(
                "aa010000000000000000000000000006", "aa01000000000006", now.minusSeconds(30), now, Map.of(), List.of());

        MessagingITSupport.produce(TOPIC, poison);
        MessagingITSupport.produce(TOPIC, valid);

        // мёртвая запись: исходные ключ и байты плюс причина, пояснение и координаты источника
        List<ConsumerRecord<byte[], byte[]>> deadLetters =
                KafkaProbe.tcs().readFromBeginning(DLQ_TOPIC, 1, MessagingITSupport.AWAIT);
        assertThat(deadLetters).hasSize(1);
        ConsumerRecord<byte[], byte[]> deadLetter = deadLetters.getFirst();
        assertThat(new String(deadLetter.key(), StandardCharsets.UTF_8)).isEqualTo(poison.key());
        assertThat(deadLetter.value()).isEqualTo(poison.value());
        assertThat(headerValue(deadLetter, "tcs-dlq-reason")).isEqualTo("UNDECODABLE");
        assertThat(headerValue(deadLetter, "tcs-dlq-exception")).isNotBlank();
        assertThat(headerValue(deadLetter, "tcs-dlq-source-partition")).isNotBlank();
        assertThat(headerValue(deadLetter, "tcs-dlq-source-offset")).isNotBlank();

        // потребление продолжается: следующая валидная запись записана
        MessagingITSupport.awaitJdbcSpanRow("aa010000000000000000000000000006");
    }

    private double counterValue(String name, String outcome) {
        Search search = registry.find(name);
        Counter counter = outcome == null
                ? search.counter()
                : search.tag("outcome", outcome).counter();
        return counter == null ? 0.0 : counter.count();
    }

    private static UUID id(String traceIdHex) {
        return DomainIds.traceId(traceIdHex).toUuid();
    }

    private static String headerValue(ConsumerRecord<byte[], byte[]> record, String name) {
        Header header = record.headers().lastHeader(name);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }
}
