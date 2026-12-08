package ru.aasmc.tracing.collector.opensearch.codec;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import ru.aasmc.tracing.collector.persistence.AttributeRow;
import ru.aasmc.tracing.collector.persistence.ResourceRow;
import ru.aasmc.tracing.collector.persistence.SpanRow;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Преобразует persistence rows в полные OpenSearch-документы и вычисляет canonical content hash. Маппер не знает о
 * transport, bucket или Kafka offsets: его детерминированный результат зависит только от содержимого строк.
 * Версия схемы и end_time добавляются здесь, а не изменяются исходные rows или публичные DTO.
 */
public final class OpenSearchDocumentMapper {

    /** Версия документов, записываемых этим маппером. */
    public static final int SCHEMA_VERSION = 1;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * Создаёт полный span document, включая unsigned IDs и точный end_time. start_time уже усечено persistence
     * builder до микросекунд, поэтому дополнительное округление здесь не меняет исходную строку. durationNanos
     * прибавляется к ней без усечения, сохраняя точный порядок при одинаковых start_time.
     *
     * @param row исходная строка спана
     * @return документ со всеми scalar/JSON-полями, schema_version=1 и canonical content_hash
     */
    public SpanDocument span(SpanRow row) {
        return new SpanDocument(
                        SCHEMA_VERSION,
                        "",
                        DocumentIds.traceId(row.traceId()),
                        DocumentIds.spanId(row.spanId()),
                        row.parentSpanId() == null ? null : DocumentIds.spanId(row.parentSpanId()),
                        DocumentIds.resourceHash(row.resourceHash()),
                        row.receivedAt(),
                        row.startTime(),
                        row.startTime().plusNanos(row.durationNanos()),
                        row.durationNanos(),
                        row.flags(),
                        row.kind(),
                        row.statusCode(),
                        row.serviceName(),
                        row.name(),
                        row.scopeName(),
                        row.scopeVersion(),
                        row.statusMessage(),
                        row.traceState(),
                        json(row.droppedCountsJson()),
                        json(row.scopeAttributesJson()),
                        json(row.attributesJson()),
                        json(row.eventsJson()),
                        json(row.linksJson()))
                .withContentHash();
    }

    /**
     * Создаёт searchable attribute document. AttributeRow не содержит resource hash, поэтому writer передаёт его из
     * соответствующего спана и тем самым сохраняет routing/resource семантику шаблона.
     *
     * @param row исходная строка атрибута
     * @param resourceHash resource hash соответствующего спана
     * @return документ с исходными key/value, идентификаторами и content_hash
     */
    public AttributeDocument attribute(AttributeRow row, long resourceHash) {
        return new AttributeDocument(
                        SCHEMA_VERSION,
                        "",
                        DocumentIds.traceId(row.traceId()),
                        DocumentIds.spanId(row.spanId()),
                        DocumentIds.resourceHash(resourceHash),
                        row.receivedAt(),
                        row.startTime(),
                        row.key(),
                        row.value())
                .withContentHash();
    }

    /**
     * Создаёт resource document с исходным JSON и nullable schemaUrl/seenAt.
     *
     * @param row исходная строка ресурса
     * @return документ ресурса с unsigned hash и content_hash
     */
    public ResourceDocument resource(ResourceRow row) {
        return new ResourceDocument(
                        SCHEMA_VERSION,
                        "",
                        DocumentIds.resourceHash(row.hash()),
                        row.schemaUrl(),
                        json(row.attributesJson()),
                        row.seenAt())
                .withContentHash();
    }

    /**
     * Разбирает nullable JSON-текст без изменения числовых, вложенных и байтовых форм. Пустая ссылка означает
     * отсутствие поля, а не JSON null; существующее JSON null внутри объекта сохраняется как NullNode.
     *
     * @param source JSON-текст или {@code null}
     * @return JsonNode или {@code null}, если source отсутствует
     */
    public static JsonNode json(String source) {
        return source == null ? null : JSON.readTree(source);
    }

    /**
     * Вычисляет SHA-256 от канонической формы документа. content_hash удаляется перед хэшированием, а технические
     * _seq_no, _version, PIT и write-time metadata не добавляются никогда. Объектные ключи сортируются рекурсивно,
     * порядок массивов сохраняется, поэтому порядок полей исходного JSON не меняет hash, а порядок событий — меняет.
     *
     * @param document документ любого поддерживаемого типа
     * @return 64 lowercase hex-символа SHA-256
     */
    static String contentHash(Object document) {
        ObjectNode canonical = switch (document) {
            case SpanDocument span -> span.toJson();
            case AttributeDocument attribute -> attribute.toJson();
            case ResourceDocument resource -> resource.toJson();
            default -> throw new IllegalArgumentException("Unsupported document type: " + document.getClass());
        };
        canonical.remove("content_hash");
        return DocumentIds.sha256ForCodec(canonicalString(canonical));
    }

    private static String canonicalString(JsonNode node) {
        return canonicalTree(node).toString();
    }

    /**
     * Возвращает копию JSON с лексикографически отсортированными полями объектов. Сортировка нужна только для hash:
     * в сами документы попадает исходный JsonNode, поэтому семантика и порядок исходного источника не переписываются.
     *
     * @param node произвольный JSON-узел
     * @return каноническая копия узла
     */
    private static JsonNode canonicalTree(JsonNode node) {
        if (node instanceof ObjectNode object) {
            ObjectNode sorted = JSON.createObjectNode();
            List<Map.Entry<String, JsonNode>> fields = new ArrayList<>(object.properties());
            fields.sort(Comparator.comparing(Map.Entry::getKey));
            fields.forEach(entry -> sorted.set(entry.getKey(), canonicalTree(entry.getValue())));
            return sorted;
        }
        if (node instanceof ArrayNode array) {
            ArrayNode copy = JSON.createArrayNode();
            array.forEach(item -> copy.add(canonicalTree(item)));
            return copy;
        }
        return node;
    }
}
