package ru.aasmc.tracing.collector.persistence;

import java.util.List;

/**
 * Всё, что записывает один пакет опроса Kafka: ресурсы, спаны и строки индекса атрибутов, построенные из принятых
 * записей. Списки — неизменяемые копии.
 *
 * <p>Строки одного пакета никогда не повторяют хеш ресурса, спан или строку атрибута: upsert ресурсов падает на
 * операторе, затрагивающем одну строку дважды, поэтому дубликаты удаляются до записи.
 *
 * @param resources различные ресурсы пакета
 * @param spans спаны пакета
 * @param attributes строки индекса атрибутов пакета
 */
public record IngestBatch(List<ResourceRow> resources, List<SpanRow> spans, List<AttributeRow> attributes) {

    public IngestBatch {
        resources = List.copyOf(resources);
        spans = List.copyOf(spans);
        attributes = List.copyOf(attributes);
    }
}
