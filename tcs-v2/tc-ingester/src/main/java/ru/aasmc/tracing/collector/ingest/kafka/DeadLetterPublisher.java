package ru.aasmc.tracing.collector.ingest.kafka;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.ingest.decode.RejectionReason;

/**
 * Публикует отклонённые записи в мёртвую очередь {@code otlp-traces.dlq}.
 *
 * <p>Мёртвая запись несёт исходные ключ и значение без изменений и заголовки: {@code tcs-dlq-reason} — причина,
 * {@code tcs-dlq-exception} — пояснение (может быть пустым), {@code tcs-dlq-source-partition} и
 * {@code tcs-dlq-source-offset} — координаты исходной записи.
 *
 * <p>Отправка синхронная: подтверждение брокера ждётся не дольше настроенного таймаута, и недоступность мёртвой
 * очереди роняет весь пакет (он будет повторён), а не теряет отравленную запись. Повтор после позднего сбоя базы
 * может опубликовать одну и ту же отравленную запись дважды — потребители мёртвой очереди обязаны это терпеть.
 */
public interface DeadLetterPublisher {

    /**
     * Публикует отклонённую запись и ждёт подтверждения.
     *
     * @param record исходная запись {@code otlp-traces}
     * @param reason причина отказа
     * @param detail пояснение для {@code tcs-dlq-exception} или {@code null}
     * @throws RuntimeException при таймауте или ошибке отправки — вызывающий не перехватывает её, и пакет
     *     повторяется целиком
     */
    void publish(ConsumerRecord<String, byte[]> record, RejectionReason reason, @Nullable String detail);
}
