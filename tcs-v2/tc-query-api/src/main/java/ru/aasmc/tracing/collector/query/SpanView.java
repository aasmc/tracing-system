package ru.aasmc.tracing.collector.query;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Один спан трейса со всем содержимым.
 *
 * @param spanId спан, 16 шестнадцатеричных символов в нижнем регистре
 * @param parentSpanId родительский спан или {@code null} у корневого
 * @param name имя спана
 * @param kind вид спана: {@code INTERNAL}, {@code SERVER}, {@code CLIENT}, {@code PRODUCER} или {@code CONSUMER}
 * @param serviceName сервис, породивший спан
 * @param start время начала спана
 * @param durationNanos точная длительность спана в наносекундах
 * @param statusCode статус спана: {@code UNSET}, {@code OK} или {@code ERROR}
 * @param statusMessage сообщение статуса или {@code null}
 * @param attributes атрибуты спана, неизменяемая копия
 * @param events события спана, неизменяемая копия
 * @param links ссылки спана на спаны других трейсов, неизменяемая копия
 * @param resource хеш ресурса, принёсшего спан, 16 шестнадцатеричных символов; ключ в
 *     {@link TraceView#resources()}. Строки ресурса может уже не быть — тогда ключа в отображении нет, и клиент
 *     показывает «ресурс недоступен»
 * @param scope область видимости инструментации
 * @param receivedAt когда коллектор принял спан; определяет срок хранения
 */
public record SpanView(
        String spanId,
        @Nullable String parentSpanId,
        String name,
        String kind,
        String serviceName,
        Instant start,
        long durationNanos,
        String statusCode,
        @Nullable String statusMessage,
        List<AttributeView> attributes,
        List<EventView> events,
        List<LinkView> links,
        String resource,
        ScopeView scope,
        Instant receivedAt) {

    public SpanView {
        Objects.requireNonNull(spanId, "spanId");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(serviceName, "serviceName");
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(statusCode, "statusCode");
        attributes = List.copyOf(attributes);
        events = List.copyOf(events);
        links = List.copyOf(links);
        Objects.requireNonNull(resource, "resource");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(receivedAt, "receivedAt");
    }
}
