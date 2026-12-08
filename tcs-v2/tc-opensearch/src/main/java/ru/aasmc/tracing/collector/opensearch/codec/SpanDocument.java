package ru.aasmc.tracing.collector.opensearch.codec;

import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.persistence.SpanRow;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Полный документ спана в схеме v1. Все scalar-поля исходной строки сохраняются, произвольный OTLP JSON остаётся
 * JsonNode без преобразования типов, а technical metadata OpenSearch отсутствует. Нулевые optional-поля не пишутся
 * в _source, обязательный JSON-объект attributes присутствует всегда.
 *
 * @param schemaVersion версия схемы документа, всегда 1 в текущем writer
 * @param contentHash SHA-256 канонического содержимого без этого поля и технических метаданных
 * @param traceId 32 lowercase hex-символа трейса
 * @param spanId 16 lowercase hex-символов спана
 * @param parentSpanId 16 hex-символов родителя или {@code null} у корневого спана
 * @param resourceHash 16 hex-символов ресурса
 * @param receivedAt исходная метка записи Kafka, также определяющая bucket и natural ID
 * @param startTime начало спана, усечённое до микросекунд для совместимости API
 * @param endTime точный конец: startTime + durationNanos, без потери наносекунд для сортировки
 * @param durationNanos длительность спана в наносекундах
 * @param flags флаги OTLP спана
 * @param kind код вида спана OTLP
 * @param statusCode код статуса OTLP
 * @param serviceName имя сервиса ресурса
 * @param name имя спана
 * @param scopeName имя области инструментации
 * @param scopeVersion версия области или {@code null}
 * @param statusMessage сообщение статуса или {@code null}
 * @param traceState W3C tracestate или {@code null}
 * @param droppedCounts произвольные счётчики потерянного или {@code null}
 * @param scopeAttributes атрибуты области или {@code null}
 * @param attributes атрибуты спана с исходными JSON-типами
 * @param events события спана или {@code null}
 * @param links ссылки спана или {@code null}
 */
public record SpanDocument(
        int schemaVersion,
        String contentHash,
        String traceId,
        String spanId,
        @Nullable String parentSpanId,
        String resourceHash,
        Instant receivedAt,
        Instant startTime,
        Instant endTime,
        long durationNanos,
        int flags,
        int kind,
        int statusCode,
        String serviceName,
        String name,
        String scopeName,
        @Nullable String scopeVersion,
        @Nullable String statusMessage,
        @Nullable String traceState,
        @Nullable JsonNode droppedCounts,
        @Nullable JsonNode scopeAttributes,
        JsonNode attributes,
        @Nullable JsonNode events,
        @Nullable JsonNode links) {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * Проверяет обязательную часть документа, нарушение которой сделало бы дедупликацию или чтение неоднозначной.
     *
     * @throws IllegalArgumentException если schemaVersion неположителен
     * @throws NullPointerException если отсутствует обязательное поле
     */
    public SpanDocument {
        if (schemaVersion <= 0) {
            throw new IllegalArgumentException("schemaVersion must be positive");
        }
        Objects.requireNonNull(contentHash, "contentHash");
        Objects.requireNonNull(traceId, "traceId");
        Objects.requireNonNull(spanId, "spanId");
        Objects.requireNonNull(resourceHash, "resourceHash");
        Objects.requireNonNull(receivedAt, "receivedAt");
        Objects.requireNonNull(startTime, "startTime");
        Objects.requireNonNull(endTime, "endTime");
        Objects.requireNonNull(serviceName, "serviceName");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(scopeName, "scopeName");
        Objects.requireNonNull(attributes, "attributes");
    }

    /**
     * Сериализует документ в snake_case без аннотаций и без null-полей. Исходные JsonNode передаются напрямую, поэтому
     * int64, double, kvlist, bytes и вложенные объекты не приводятся к строкам.
     *
     * @return объект для записи в OpenSearch и canonical hashing
     */
    public ObjectNode toJson() {
        ObjectNode json = JSON.createObjectNode();
        json.put("schema_version", schemaVersion);
        json.put("content_hash", contentHash);
        json.put("trace_id", traceId);
        json.put("span_id", spanId);
        if (parentSpanId != null) {
            json.put("parent_span_id", parentSpanId);
        }
        json.put("resource_hash", resourceHash);
        json.put("received_at", receivedAt.toString());
        json.put("start_time", startTime.toString());
        json.put("end_time", endTime.toString());
        json.put("duration_ns", durationNanos);
        json.put("flags", flags);
        json.put("kind", kind);
        json.put("status_code", statusCode);
        json.put("service_name", serviceName);
        json.put("name", name);
        json.put("scope_name", scopeName);
        if (scopeVersion != null) {
            json.put("scope_version", scopeVersion);
        }
        if (statusMessage != null) {
            json.put("status_message", statusMessage);
        }
        if (traceState != null) {
            json.put("trace_state", traceState);
        }
        if (droppedCounts != null) {
            json.set("dropped_counts", droppedCounts);
        }
        if (scopeAttributes != null) {
            json.set("scope_attributes", scopeAttributes);
        }
        json.set("attributes", attributes);
        if (events != null) {
            json.set("events", events);
        }
        if (links != null) {
            json.set("links", links);
        }
        return json;
    }

    /**
     * Возвращает копию документа с вычисленным content_hash, не изменяя остальные компоненты.
     *
     * @return документ с теми же данными и SHA-256 канонического содержимого
     */
    SpanDocument withContentHash() {
        return new SpanDocument(
                schemaVersion,
                OpenSearchDocumentMapper.contentHash(this),
                traceId,
                spanId,
                parentSpanId,
                resourceHash,
                receivedAt,
                startTime,
                endTime,
                durationNanos,
                flags,
                kind,
                statusCode,
                serviceName,
                name,
                scopeName,
                scopeVersion,
                statusMessage,
                traceState,
                droppedCounts,
                scopeAttributes,
                attributes,
                events,
                links);
    }

    /**
     * Восстанавливает исходную строку persistence-порта. endTime и contentHash не входят в SpanRow, а durationNanos
     * уже содержит всё необходимое для их повторного вычисления.
     *
     * @return строка со всеми исходными scalar-полями и JSON-текстом без потери JSON-типов
     */
    public SpanRow toRow() {
        return new SpanRow(
                receivedAt,
                startTime,
                HexFormat.fromHexDigitsToLong(spanId),
                durationNanos,
                parentSpanId == null ? null : HexFormat.fromHexDigitsToLong(parentSpanId),
                HexFormat.fromHexDigitsToLong(resourceHash),
                DocumentIds.traceId(traceId).toUuid(),
                flags,
                kind,
                statusCode,
                serviceName,
                name,
                scopeName,
                scopeVersion,
                statusMessage,
                traceState,
                droppedCounts == null ? null : droppedCounts.toString(),
                scopeAttributes == null ? null : scopeAttributes.toString(),
                attributes.toString(),
                events == null ? null : events.toString(),
                links == null ? null : links.toString());
    }
}
