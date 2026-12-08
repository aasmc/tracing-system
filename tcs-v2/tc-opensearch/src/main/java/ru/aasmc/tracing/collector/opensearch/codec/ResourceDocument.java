package ru.aasmc.tracing.collector.opensearch.codec;

import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.persistence.ResourceRow;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Ресурс внутри временного bucket. Копирование ресурса в каждый bucket устраняет гонку глобального last_seen_at и
 * связывает его срок жизни с bucket, а не с отдельным документом очистки.
 *
 * @param schemaVersion версия схемы документа, всегда 1
 * @param contentHash SHA-256 содержимого документа без технических метаданных
 * @param resourceHash 16 lowercase hex-символов unsigned resource hash
 * @param schemaUrl URL схемы ресурса или {@code null}; keyword хранится, но не индексируется
 * @param attributes исходные атрибуты ресурса с сохранёнными JSON-типами
 * @param seenAt наибольшее receivedAt ресурса именно в этом bucket или {@code null} при чтении неизвестного момента
 */
public record ResourceDocument(
        int schemaVersion,
        String contentHash,
        String resourceHash,
        @Nullable String schemaUrl,
        JsonNode attributes,
        @Nullable Instant seenAt) {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * Проверяет обязательные поля ресурса и его content hash.
     *
     * @throws IllegalArgumentException если schemaVersion неположителен
     * @throws NullPointerException если отсутствует resourceHash или attributes
     */
    public ResourceDocument {
        if (schemaVersion <= 0) {
            throw new IllegalArgumentException("schemaVersion must be positive");
        }
        Objects.requireNonNull(contentHash, "contentHash");
        Objects.requireNonNull(resourceHash, "resourceHash");
        Objects.requireNonNull(attributes, "attributes");
    }

    /**
     * Сериализует ресурс в snake_case, опуская только отсутствующие schemaUrl и seenAt. Объект attributes передаётся
     * без преобразования, а schema_url остаётся в _source, хотя и не индексируется.
     *
     * @return объект для записи в OpenSearch и canonical hashing
     */
    public ObjectNode toJson() {
        ObjectNode json = JSON.createObjectNode();
        json.put("schema_version", schemaVersion);
        json.put("content_hash", contentHash);
        json.put("resource_hash", resourceHash);
        if (schemaUrl != null) {
            json.put("schema_url", schemaUrl);
        }
        json.set("attributes", attributes);
        if (seenAt != null) {
            json.put("seen_at", seenAt.toString());
        }
        return json;
    }

    /**
     * Восстанавливает bucket-local ресурс из snake_case _source без автоматического преобразования атрибутов.
     * Отсутствующие optional schema_url/seen_at остаются null, обязательные поля проверяются конструктором.
     *
     * @param json исходный _source ресурса
     * @return проверенный resource document
     */
    public static ResourceDocument fromJson(JsonNode json) {
        JsonNode schemaUrl = json.get("schema_url");
        JsonNode seenAt = json.get("seen_at");
        return new ResourceDocument(
                json.get("schema_version").intValue(),
                json.get("content_hash").stringValue(),
                json.get("resource_hash").stringValue(),
                schemaUrl == null || schemaUrl.isNull() ? null : schemaUrl.stringValue(),
                json.get("attributes"),
                seenAt == null || seenAt.isNull() ? null : Instant.parse(seenAt.stringValue()));
    }

    /**
     * Возвращает копию ресурса с вычисленным content_hash.
     *
     * @return документ с теми же данными и SHA-256 содержимого
     */
    ResourceDocument withContentHash() {
        return new ResourceDocument(
                schemaVersion, OpenSearchDocumentMapper.contentHash(this), resourceHash, schemaUrl, attributes, seenAt);
    }

    /**
     * Восстанавливает исходную строку ресурса. Значение seenAt остаётся nullable, как и в persistence-порту.
     *
     * @return строка ресурса с исходным signed hash и JSON-текстом атрибутов
     */
    public ResourceRow toRow() {
        return new ResourceRow(HexFormat.fromHexDigitsToLong(resourceHash), attributes.toString(), schemaUrl, seenAt);
    }
}
