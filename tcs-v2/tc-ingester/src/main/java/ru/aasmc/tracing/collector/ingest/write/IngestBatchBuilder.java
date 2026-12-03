package ru.aasmc.tracing.collector.ingest.write;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue;
import ru.aasmc.tracing.collector.domain.attribute.IndexedValues;
import ru.aasmc.tracing.collector.domain.attribute.SearchableKeys;
import ru.aasmc.tracing.collector.domain.trace.DroppedCounts;
import ru.aasmc.tracing.collector.domain.trace.InstrumentationScope;
import ru.aasmc.tracing.collector.domain.trace.ResourceHash;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.ingest.decode.DecodedRecord;
import ru.aasmc.tracing.collector.ingest.decode.DecodedResourceSpans;
import ru.aasmc.tracing.collector.ingest.decode.DecodedScopeSpans;
import ru.aasmc.tracing.collector.persistence.AttributeRow;
import ru.aasmc.tracing.collector.persistence.IngestBatch;
import ru.aasmc.tracing.collector.persistence.OtlpJson;
import ru.aasmc.tracing.collector.persistence.ResourceRow;
import ru.aasmc.tracing.collector.persistence.SpanRow;

/**
 * Строит {@link IngestBatch} из разобранных записей одного пакета опроса Kafka.
 *
 * <p>Для каждого ресурса считается {@link ResourceHash} по исходным protobuf-байтам ресурса и его schema URL;
 * {@code service.name} читается из атрибутов ресурса (без него — {@code unknown_service}) и копируется в каждый
 * спан. Каждый спан становится строкой таблицы спанов: время начала усекается до микросекунд, длительность
 * остаётся точной в наносекундах, атрибуты, события, ссылки и счётчики потерянного кодируются в JSON.
 *
 * <p>Строки индекса атрибутов строятся только для ключей из {@link SearchableKeys} записи (заголовки продюсера
 * плюс настроенные): канонические формы значений даёт доменный {@link IndexedValues}, значения длиннее
 * настроенного предела не индексируются, число значений на спан ограничено настройкой — лишние отбрасываются в
 * порядке атрибутов.
 *
 * <p>Строки дедуплицируются внутри пакета (та же запись могла прийти дважды): upsert ресурсов падает на
 * операторе, затрагивающем одну строку дважды, поэтому ресурсы сводятся по хешу с наибольшим временем
 * приёма, а повторная строка спана с той же тройкой «трейс, спан, время приёма» отбрасывается вместе со своими
 * строками атрибутов.
 */
public final class IngestBatchBuilder {

    private final int maxValueLength;
    private final int maxValuesPerSpan;

    public IngestBatchBuilder(int maxValueLength, int maxValuesPerSpan) {
        this.maxValueLength = maxValueLength;
        this.maxValuesPerSpan = maxValuesPerSpan;
    }

    /**
     * Разобранная запись вместе с метаданными её приёма: декодер их не знает, их проставляет вызывающий.
     *
     * @param record разобранная запись
     * @param receivedAt метка записи Kafka; становится временем приёма каждой строки и решает партицию и срок
     *     хранения
     * @param searchableKeys ключи атрибутов, индексируемые для этой записи
     */
    public record StampedRecord(DecodedRecord.Accepted record, Instant receivedAt, SearchableKeys searchableKeys) {

        public StampedRecord {
            Objects.requireNonNull(record, "record");
            Objects.requireNonNull(receivedAt, "receivedAt");
            Objects.requireNonNull(searchableKeys, "searchableKeys");
        }
    }

    /**
     * Строит пакет записи.
     *
     * @param records принятые записи пакета опроса, каждая со своим временем приёма и поисковыми ключами
     * @return построенный пакет и число поисковых значений, отброшенных по длине; пакет может быть пустым,
     *     если записей не было или они не несли спанов
     */
    public BuiltBatch build(List<StampedRecord> records) {
        Map<Long, ResourceRow> resources = new LinkedHashMap<>();
        Map<SpanKey, SpanRow> spans = new LinkedHashMap<>();
        List<AttributeRow> attributeRows = new ArrayList<>();
        int tooLongValues = 0;
        for (StampedRecord stamped : records) {
            for (DecodedResourceSpans resourceSpans : stamped.record().resourceSpans()) {
                long resourceHash = ResourceHash.of(
                                resourceSpans.encodedResource(),
                                resourceSpans.resource().schemaUrl())
                        .value();
                accumulateResource(resources, resourceSpans, resourceHash, stamped.receivedAt());
                String serviceName = resourceSpans.resource().serviceName();
                for (DecodedScopeSpans scopeSpans : resourceSpans.scopes()) {
                    for (Span span : scopeSpans.spans()) {
                        SpanKey key = new SpanKey(span, stamped.receivedAt());
                        if (spans.containsKey(key)) {
                            continue;
                        }
                        spans.put(key, spanRow(span, scopeSpans.scope(), serviceName, resourceHash, stamped));
                        IndexedRows indexed = attributeRows(span, stamped);
                        attributeRows.addAll(indexed.rows());
                        tooLongValues += indexed.tooLong();
                    }
                }
            }
        }
        return new BuiltBatch(
                new IngestBatch(List.copyOf(resources.values()), List.copyOf(spans.values()), attributeRows),
                tooLongValues);
    }

    /**
     * Построенный пакет вместе с побочным итогом индексации: значения атрибутов, не попавшие в индекс из-за
     * предела длины, иначе не наблюдаемы — вызывающий считает их в метрике.
     *
     * @param batch пакет для записи
     * @param tooLongValues число поисковых форм, отброшенных по длине
     */
    public record BuiltBatch(IngestBatch batch, int tooLongValues) {

        public BuiltBatch {
            Objects.requireNonNull(batch, "batch");
            if (tooLongValues < 0) {
                throw new IllegalArgumentException("tooLongValues must not be negative");
            }
        }
    }

    private static void accumulateResource(
            Map<Long, ResourceRow> resources, DecodedResourceSpans resourceSpans, long hash, Instant receivedAt) {
        String schemaUrl = resourceSpans.resource().schemaUrl();
        ResourceRow row = new ResourceRow(
                hash,
                OtlpJson.attributes(resourceSpans.resource().attributes()),
                schemaUrl.isEmpty() ? null : schemaUrl,
                receivedAt);
        resources.merge(
                hash, row, (existing, incoming) -> incoming.seenAt().isAfter(existing.seenAt()) ? incoming : existing);
    }

    private static SpanRow spanRow(
            Span span, InstrumentationScope scope, String serviceName, long resourceHash, StampedRecord stamped) {
        return new SpanRow(
                stamped.receivedAt(),
                span.start().toMicrosInstant(),
                span.spanId().value(),
                span.durationNanos(),
                span.parentSpanId() == null ? null : span.parentSpanId().value(),
                resourceHash,
                span.traceId().toUuid(),
                span.flags(),
                span.kind().code(),
                span.status().code().code(),
                serviceName,
                span.name(),
                scope.name(),
                scope.version().isEmpty() ? null : scope.version(),
                span.status().message().isEmpty() ? null : span.status().message(),
                span.traceState().isEmpty() ? null : span.traceState(),
                DroppedCounts.NONE.equals(span.dropped()) ? null : OtlpJson.droppedCounts(span.dropped()),
                scope.attributes().values().isEmpty() ? null : OtlpJson.attributes(scope.attributes()),
                OtlpJson.attributes(span.attributes()),
                span.events().isEmpty() ? null : OtlpJson.events(span.events()),
                span.links().isEmpty() ? null : OtlpJson.links(span.links()));
    }

    private IndexedRows attributeRows(Span span, StampedRecord stamped) {
        List<AttributeRow> rows = new ArrayList<>();
        int tooLong = 0;
        for (Map.Entry<String, AttributeValue> attribute :
                span.attributes().values().entrySet()) {
            if (!stamped.searchableKeys().contains(attribute.getKey())) {
                continue;
            }
            tooLong += IndexedValues.tooLong(attribute.getValue(), maxValueLength);
            for (String form : IndexedValues.of(attribute.getValue(), maxValueLength)) {
                if (rows.size() >= maxValuesPerSpan) {
                    return new IndexedRows(rows, tooLong);
                }
                rows.add(new AttributeRow(
                        stamped.receivedAt(),
                        span.start().toMicrosInstant(),
                        span.spanId().value(),
                        span.traceId().toUuid(),
                        attribute.getKey(),
                        form));
            }
        }
        return new IndexedRows(rows, tooLong);
    }

    /** Строки индекса одного спана и число его поисковых форм, отброшенных по длине. */
    private record IndexedRows(List<AttributeRow> rows, int tooLong) {}

    private record SpanKey(SpanId spanId, TraceId traceId, Instant receivedAt) {

        SpanKey(Span span, Instant receivedAt) {
            this(span.spanId(), span.traceId(), receivedAt);
        }
    }
}
