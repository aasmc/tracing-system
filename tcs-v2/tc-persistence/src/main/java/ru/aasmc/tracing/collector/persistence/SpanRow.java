package ru.aasmc.tracing.collector.persistence;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Одна строка таблицы спанов: один OTLP-спан со ссылкой на ресурс и JSON-полезными нагрузками.
 *
 * <p>Атрибуты, события, ссылки, атрибуты области видимости и счётчики потерянного передаются JSON-текстом и
 * приводятся к {@code jsonb} записывающим оператором, поэтому строка не несёт типов JSON-библиотек.
 *
 * @param receivedAt метка записи Kafka, принёсшей спан; определяет партицию и срок хранения
 * @param startTime время начала спана, усечённое до микросекунд
 * @param spanId идентификатор спана — 8-байтовое значение OTLP как знаковое big-endian long
 * @param durationNanos точная длительность спана: конец минус начало в наносекундах
 * @param parentSpanId идентификатор родительского спана или {@code null} у корневого
 * @param resourceHash хеш ресурса, принёсшего спан
 * @param traceId идентификатор трейса как UUID
 * @param flags флаги спана OTLP: младший байт — флаги трассировки W3C, старше — биты удалённого родителя
 * @param kind код вида спана OTLP: 0 не задан, 1 internal, 2 server, 3 client, 4 producer, 5 consumer
 * @param statusCode код статуса OTLP: 0 unset, 1 ok, 2 error
 * @param serviceName {@code service.name} ресурса, скопированное сюда, чтобы сводкам не нужен был join ресурсов
 * @param name имя спана
 * @param scopeName имя области видимости инструментации
 * @param scopeVersion версия области видимости инструментации или {@code null}
 * @param statusMessage сообщение статуса или {@code null}
 * @param traceState tracestate W3C или {@code null}
 * @param droppedCountsJson счётчики атрибутов, событий и ссылок, отброшенных продюсером, JSON-объектом, или
 *     {@code null}, если ничего не отброшено
 * @param scopeAttributesJson атрибуты области видимости инструментации JSON-объектом или {@code null}
 * @param attributesJson атрибуты спана JSON-объектом, {@code "{}"}, если их нет
 * @param eventsJson события спана JSON-массивом или {@code null}
 * @param linksJson ссылки спана JSON-массивом или {@code null}
 */
public record SpanRow(
        Instant receivedAt,
        Instant startTime,
        long spanId,
        long durationNanos,
        @Nullable Long parentSpanId,
        long resourceHash,
        UUID traceId,
        int flags,
        int kind,
        int statusCode,
        String serviceName,
        String name,
        String scopeName,
        @Nullable String scopeVersion,
        @Nullable String statusMessage,
        @Nullable String traceState,
        @Nullable String droppedCountsJson,
        @Nullable String scopeAttributesJson,
        String attributesJson,
        @Nullable String eventsJson,
        @Nullable String linksJson) {

    public SpanRow {
        Objects.requireNonNull(receivedAt, "receivedAt");
        Objects.requireNonNull(startTime, "startTime");
        Objects.requireNonNull(traceId, "traceId");
        Objects.requireNonNull(serviceName, "serviceName");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(scopeName, "scopeName");
        Objects.requireNonNull(attributesJson, "attributesJson");
    }
}
