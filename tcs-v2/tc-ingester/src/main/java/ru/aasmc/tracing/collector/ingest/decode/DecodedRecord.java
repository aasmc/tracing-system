package ru.aasmc.tracing.collector.ingest.decode;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Результат разбора одной записи {@code otlp-traces}: либо разобранное содержимое, либо причина отказа.
 *
 * <p>Запись разбирается целиком: один невалидный спан отклоняет всю запись, частичного принятия нет — иначе
 * повторная обработка мёртвой очереди была бы неоднозначной.
 */
public sealed interface DecodedRecord {

    /**
     * Запись разобрана и прошла валидацию.
     *
     * @param resourceSpans группы спанов по ресурсам и областям видимости, как в OTLP-запросе; запрос без спанов
     *     даёт пустой список и ничего не записывает
     */
    record Accepted(List<DecodedResourceSpans> resourceSpans) implements DecodedRecord {

        public Accepted {
            resourceSpans = List.copyOf(resourceSpans);
        }
    }

    /**
     * Запись отклонена; вызывающий отправляет исходную запись в мёртвую очередь.
     *
     * @param reason причина отказа
     * @param detail пояснение для заголовка {@code tcs-dlq-exception} (например, сообщение об ошибке разбора)
     *     или {@code null}
     */
    record Rejected(RejectionReason reason, @Nullable String detail) implements DecodedRecord {

        public Rejected {
            Objects.requireNonNull(reason, "reason");
        }
    }
}
