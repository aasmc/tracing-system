package ru.aasmc.tracing.collector.opensearch.important;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import ru.aasmc.tracing.collector.opensearch.codec.DocumentIds;
import ru.aasmc.tracing.collector.opensearch.codec.OpenSearchDocumentMapper;
import ru.aasmc.tracing.collector.persistence.AttributeRow;
import ru.aasmc.tracing.collector.persistence.ResourceRow;
import ru.aasmc.tracing.collector.persistence.SpanRow;
import tools.jackson.databind.node.ObjectNode;

/** Использует ordinary codec для полных important copies и добавляет только per-trace resource поля. */
final class ImportantDocuments {

    private final OpenSearchDocumentMapper mapper = new OpenSearchDocumentMapper();

    /** Сохраняет все scalar и исходные JSON-поля спана без восстановления или приведения типов. */
    ObjectNode span(SpanRow row) {
        return mapper.span(row).toJson();
    }

    /** Сохраняет searchable пару и resource hash соответствующего спана. */
    ObjectNode attribute(AttributeRow row, long resourceHash) {
        return mapper.attribute(row, resourceHash).toJson();
    }

    /** Переносит resource в per-trace документ и заменяет bucket seen_at на долговременный last_seen_at. */
    ObjectNode resource(SpanRow span, ResourceRow resource) {
        Instant seenAt = resource.seenAt() == null ? span.receivedAt() : resource.seenAt();
        ObjectNode source = mapper.resource(
                        new ResourceRow(resource.hash(), resource.attributesJson(), resource.schemaUrl(), seenAt))
                .toJson();
        source.remove("seen_at");
        source.put("trace_id", DocumentIds.traceId(span.traceId()));
        source.put("last_seen_at", seenAt.toString());
        source.put("content_hash", hash(source));
        return source;
    }

    /** Вычисляет deterministic hash изменённого JSON без технических метаданных OpenSearch. */
    static String hash(ObjectNode source) {
        ObjectNode canonical = source.deepCopy();
        canonical.remove("content_hash");
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256")
                            .digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Every Java runtime provides SHA-256", exception);
        }
    }
}
