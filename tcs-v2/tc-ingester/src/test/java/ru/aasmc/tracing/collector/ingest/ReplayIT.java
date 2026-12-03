package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.test.context.TestPropertySource;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.collector.testmodel.ingest.OtlpRecords;
import ru.aasmc.tracing.collector.testmodel.ingest.RecordingDeadLetterPublisher;
import ru.aasmc.tracing.testinfra.JdbcProbe;
import ru.aasmc.tracing.testinfra.KafkaProbe;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TestRoles;

/**
 * Повторное чтение: после сброса группы на начало топика записи перечитываются, но строки не дублируются —
 * идемпотентность записи делает повтор безопасным. Метрики при этом — осознанно at-least-once: счётчики
 * измеряют успешно закоммиченные попытки обработки, а не уникальные строки, поэтому повторная доставка
 * считается ещё раз.
 */
@IngesterIT
@TestPropertySource(properties = {"tcs.ingest.topic=otlp-traces-m03", "spring.kafka.consumer.group-id=tc-ingester-m03"})
class ReplayIT {

    private static final String TOPIC = "otlp-traces-m03";
    private static final String GROUP = "tc-ingester-m03";

    static {
        MessagingITSupport.createTopic(TOPIC);
    }

    private final KafkaListenerEndpointRegistry listenerRegistry;
    private final RecordingDeadLetterPublisher deadLetters;
    private final MutableClock clock;
    private final MeterRegistry registry;

    ReplayIT(
            KafkaListenerEndpointRegistry listenerRegistry,
            RecordingDeadLetterPublisher deadLetters,
            MutableClock clock,
            MeterRegistry registry) {
        this.listenerRegistry = listenerRegistry;
        this.deadLetters = deadLetters;
        this.clock = clock;
        this.registry = registry;
    }

    @BeforeEach
    void realClockAndIngesterRole() {
        clock.reset();
        deadLetters.reset();
        TestRoles.asIngester();
    }

    @AfterEach
    void clearRole() {
        TestRoles.clear();
    }

    @Test
    @DisplayName("повторное чтение не создаёт новых строк и мёртвых записей, а счётчики обработки растут снова")
    void given_committedBatch_when_groupResetToBeginning_then_noNewRowsButProcessedAgain() {
        Instant now = Instant.now();
        ConsumerRecord<String, byte[]> record = OtlpRecords.singleSpan(
                "aa030000000000000000000000000001", "aa03000000000001", now.minusSeconds(30), now, Map.of(), List.of());
        RecordMetadata metadata = MessagingITSupport.produce(TOPIC, record);
        MessagingITSupport.awaitSpanRow("aa030000000000000000000000000001");
        MessagingITSupport.awaitCommittedOffsets(GROUP, TOPIC, List.of(metadata));
        double acceptedAfterFirstDelivery = counterValue("tcs.ingest.records", "accepted");
        double spansAfterFirstDelivery = counterValue("tcs.ingest.spans", null);

        // группу можно сбросить только неактивной: слушатели останавливаются и поднимаются обратно
        List<MessageListenerContainer> containers = List.copyOf(listenerRegistry.getListenerContainers());
        containers.forEach(MessageListenerContainer::stop);
        try {
            KafkaProbe.tcs().resetToBeginning(GROUP, TOPIC);
        } finally {
            containers.forEach(MessageListenerContainer::start);
        }

        // повтор дошёл до конца: смещения снова зафиксированы, а строка осталась одна
        MessagingITSupport.awaitCommittedOffsets(GROUP, TOPIC, List.of(metadata));
        assertThat(JdbcProbe.superuser()
                        .spanCount(DomainIds.traceId("aa030000000000000000000000000001")
                                .toUuid()))
                .isEqualTo(1);
        assertThat(deadLetters.published()).isEmpty();

        // метрики — at-least-once обработка: вторая доставка той же записи посчитана ещё раз
        assertThat(counterValue("tcs.ingest.records", "accepted")).isEqualTo(acceptedAfterFirstDelivery + 1);
        assertThat(counterValue("tcs.ingest.spans", null)).isEqualTo(spansAfterFirstDelivery + 1);
    }

    private double counterValue(String name, String outcome) {
        Counter counter = outcome == null
                ? registry.find(name).counter()
                : registry.find(name).tag("outcome", outcome).counter();
        return counter == null ? 0.0 : counter.count();
    }
}
