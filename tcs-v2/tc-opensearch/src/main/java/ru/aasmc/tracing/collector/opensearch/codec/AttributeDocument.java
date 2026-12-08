package ru.aasmc.tracing.collector.opensearch.codec;

import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import ru.aasmc.tracing.collector.persistence.AttributeRow;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Поисковое значение атрибута в схеме v1. Ключ и значение остаются каноническим текстом текущего ingest builder,
 * а не приводятся к числу или boolean, поэтому поиск сохраняет case-sensitive keyword-семантику.
 *
 * @param schemaVersion версия схемы документа, всегда 1
 * @param contentHash SHA-256 содержимого документа без технических метаданных
 * @param traceId 32 hex-символа трейса
 * @param spanId 16 hex-символов спана, к которому относится значение
 * @param resourceHash 16 hex-символов ресурса спана
 * @param receivedAt метка записи Kafka, входящая в bucket и natural ID
 * @param startTime начало спана, усечённое до микросекунд
 * @param key ключ атрибута
 * @param value каноническое текстовое значение атрибута
 */
public record AttributeDocument(
        int schemaVersion,
        String contentHash,
        String traceId,
        String spanId,
        String resourceHash,
        Instant receivedAt,
        Instant startTime,
        String key,
        String value) {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * Проверяет обязательные поля естественного ключа и дедупликации.
     *
     * @throws IllegalArgumentException если schemaVersion неположителен
     * @throws NullPointerException если отсутствует обязательное поле
     */
    public AttributeDocument {
        if (schemaVersion <= 0) {
            throw new IllegalArgumentException("schemaVersion must be positive");
        }
        Objects.requireNonNull(contentHash, "contentHash");
        Objects.requireNonNull(traceId, "traceId");
        Objects.requireNonNull(spanId, "spanId");
        Objects.requireNonNull(resourceHash, "resourceHash");
        Objects.requireNonNull(receivedAt, "receivedAt");
        Objects.requireNonNull(startTime, "startTime");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
    }

    /**
     * Сериализует searchable attribute в snake_case без приведения key/value к другому типу.
     *
     * @return объект для записи в OpenSearch и canonical hashing
     */
    public ObjectNode toJson() {
        ObjectNode json = JSON.createObjectNode();
        json.put("schema_version", schemaVersion);
        json.put("content_hash", contentHash);
        json.put("trace_id", traceId);
        json.put("span_id", spanId);
        json.put("resource_hash", resourceHash);
        json.put("received_at", receivedAt.toString());
        json.put("start_time", startTime.toString());
        json.put("key", key);
        json.put("value", value);
        return json;
    }

    /**
     * Возвращает копию атрибута с вычисленным content_hash.
     *
     * @return документ с теми же полями и SHA-256 содержимого
     */
    AttributeDocument withContentHash() {
        return new AttributeDocument(
                schemaVersion,
                OpenSearchDocumentMapper.contentHash(this),
                traceId,
                spanId,
                resourceHash,
                receivedAt,
                startTime,
                key,
                value);
    }

    /** Восстанавливает searchable attribute из snake_case _source без преобразования key/value к другому типу. */
    public static AttributeDocument fromJson(JsonNode json) {
        return new AttributeDocument(
                json.get("schema_version").intValue(),
                json.get("content_hash").stringValue(),
                json.get("trace_id").stringValue(),
                json.get("span_id").stringValue(),
                json.get("resource_hash").stringValue(),
                Instant.parse(json.get("received_at").stringValue()),
                Instant.parse(json.get("start_time").stringValue()),
                json.get("key").stringValue(),
                json.get("value").stringValue());
    }

    /**
     * Восстанавливает исходную строку атрибута без изменения текста ключа или значения.
     *
     * @return строка persistence-порта с исходными идентификаторами и временем
     */
    public AttributeRow toRow() {
        return new AttributeRow(
                receivedAt,
                startTime,
                HexFormat.fromHexDigitsToLong(spanId),
                DocumentIds.traceId(traceId).toUuid(),
                key,
                value);
    }
}
