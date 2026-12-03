package ru.aasmc.tracing.collector.ingest.kafka;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.jspecify.annotations.Nullable;
import org.springframework.kafka.core.KafkaTemplate;
import ru.aasmc.tracing.collector.ingest.decode.RejectionReason;

/**
 * Публикует отклонённые записи в мёртвую очередь {@code otlp-traces.dlq}: исходные ключ и значение без изменений
 * плюс заголовки с причиной и координатами исходной записи. Отправка синхронная — подтверждение ждётся не дольше
 * настроенного таймаута, а его истечение или ошибка брокера бросают исключение, роняющее пакет: отравленная
 * запись не теряется, а пакет будет повторён (и может опубликовать её второй раз — потребители мёртвой очереди
 * обязаны это терпеть).
 */
public class KafkaDeadLetterPublisher implements DeadLetterPublisher {

    public static final String REASON_HEADER = "tcs-dlq-reason";
    public static final String EXCEPTION_HEADER = "tcs-dlq-exception";
    public static final String SOURCE_PARTITION_HEADER = "tcs-dlq-source-partition";
    public static final String SOURCE_OFFSET_HEADER = "tcs-dlq-source-offset";

    private final KafkaTemplate<String, byte[]> kafkaTemplate;
    private final String deadLetterTopic;
    private final Duration sendTimeout;

    public KafkaDeadLetterPublisher(
            KafkaTemplate<String, byte[]> kafkaTemplate, String deadLetterTopic, Duration sendTimeout) {
        this.kafkaTemplate = kafkaTemplate;
        this.deadLetterTopic = deadLetterTopic;
        this.sendTimeout = sendTimeout;
    }

    @Override
    public void publish(ConsumerRecord<String, byte[]> record, RejectionReason reason, @Nullable String detail) {
        ProducerRecord<String, byte[]> deadLetter = new ProducerRecord<>(
                deadLetterTopic,
                null,
                record.key(),
                record.value(),
                List.of(
                        header(REASON_HEADER, reason.name()),
                        header(EXCEPTION_HEADER, detail == null ? "" : detail),
                        header(SOURCE_PARTITION_HEADER, Integer.toString(record.partition())),
                        header(SOURCE_OFFSET_HEADER, Long.toString(record.offset()))));
        try {
            kafkaTemplate.send(deadLetter).get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("dead-letter publish interrupted", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("dead-letter publish to " + deadLetterTopic + " failed", e);
        }
    }

    private static RecordHeader header(String name, String value) {
        return new RecordHeader(name, value.getBytes(StandardCharsets.UTF_8));
    }
}
