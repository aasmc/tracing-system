package ru.aasmc.tracing.collector.testmodel.db;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.domain.attribute.IndexedValues;
import ru.aasmc.tracing.collector.domain.trace.DroppedCounts;
import ru.aasmc.tracing.collector.domain.trace.ResourceHash;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.SpanWithService;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.AttributeRow;
import ru.aasmc.tracing.collector.persistence.IngestBatch;
import ru.aasmc.tracing.collector.persistence.OtlpJson;
import ru.aasmc.tracing.collector.persistence.ResourceRow;
import ru.aasmc.tracing.collector.persistence.SpanRow;

/**
 * Строит {@link IngestBatch} из доменных спанов так, как это делал бы ingester, для тестов персистентности.
 *
 * <p>Каждая строка получает {@link #receivedAt(Instant) время приёма} пакета. Спаны группируются по имени сервиса
 * в одну {@link ResourceRow} на каждый различный сервис; сервис, объявленный через {@link #resource}, сохраняет
 * свои атрибуты и schema URL, любой другой получает {@code {"service.name": "<name>"}} и пустой schema URL. Хеши
 * ресурсов — {@link ResourceHash#of} от имени сервиса и schema URL: детерминированы для сервиса, но это не тот
 * хеш, что ingester считает по protobuf-кодировке, поэтому тесты не должны сравнивать их с хешами продюсера.
 *
 * <p>Атрибуты спана, чей ключ зарегистрирован через {@link #searchableKeys}, дополнительно порождают по одной
 * {@link AttributeRow} на каноническое значение через доменный {@link IndexedValues}; число значений здесь не
 * ограничивается — это забота ingester'а. Спаны дедуплицируются по идентификаторам трейса и спана, ресурсы — по
 * имени сервиса. Сообщения статуса, tracestate и счётчики потерянного сохраняются, только когда присутствуют, в
 * соответствии с nullable-колонками; колонки области видимости инструментации хранятся со значениями OTLP по
 * умолчанию (пустое имя, без версии и атрибутов), потому что доменный спан область видимости не несёт.
 */
public final class IngestBatchBuilder {

    private Instant receivedAt;
    private final Set<String> searchableKeys = new LinkedHashSet<>();
    private int maxIndexedValueLength = 256;
    private final Map<String, ResourceSpec> resourcesByService = new LinkedHashMap<>();
    private final Map<SpanKey, SpanWithService> spans = new LinkedHashMap<>();

    private IngestBatchBuilder() {}

    public static IngestBatchBuilder aBatch() {
        return new IngestBatchBuilder();
    }

    /** Хеш, который этот построитель даёт ресурсу сервиса, — чтобы находить строку в проверках. */
    public static long resourceHashOf(String serviceName, @Nullable String schemaUrl) {
        return ResourceHash.of(serviceName.getBytes(StandardCharsets.UTF_8), schemaUrl == null ? "" : schemaUrl)
                .value();
    }

    /** Метка записи Kafka, с которой сохраняется каждая строка пакета; обязательна. */
    public IngestBatchBuilder receivedAt(Instant value) {
        receivedAt = value;
        return this;
    }

    /** Ключи атрибутов, чьи значения индексируются в таблицу атрибутов трейсов. */
    public IngestBatchBuilder searchableKeys(String... keys) {
        searchableKeys.addAll(List.of(keys));
        return this;
    }

    /** Наибольшая длина канонической формы значения, которая ещё индексируется, в кодовых точках; по умолчанию 256. */
    public IngestBatchBuilder maxIndexedValueLength(int value) {
        maxIndexedValueLength = value;
        return this;
    }

    /**
     * Явно объявляет ресурс сервиса. Спаны, добавленные с этим именем сервиса, ссылаются на него; без объявления
     * они получают ресурс только с {@code service.name}.
     *
     * @param schemaUrl OTLP schema URL ресурса или {@code null}, если его нет
     */
    public IngestBatchBuilder resource(String serviceName, String attributesJson, @Nullable String schemaUrl) {
        resourcesByService.put(serviceName, new ResourceSpec(serviceName, attributesJson, schemaUrl));
        return this;
    }

    /** Добавляет спан заданного сервиса; из спанов с одной парой «трейс, спан» побеждает первый. */
    public IngestBatchBuilder span(Span span, String serviceName) {
        spans.putIfAbsent(new SpanKey(span.traceId(), span.spanId()), new SpanWithService(serviceName, span));
        return this;
    }

    public IngestBatch build() {
        Objects.requireNonNull(receivedAt, "receivedAt");
        spans.values()
                .forEach(span -> resourcesByService.computeIfAbsent(
                        span.serviceName(),
                        name -> new ResourceSpec(name, "{\"service.name\":" + OtlpJson.quote(name) + '}', null)));
        List<ResourceRow> resourceRows = new ArrayList<>(resourcesByService.size());
        Map<String, Long> hashByService = new LinkedHashMap<>();
        resourcesByService.values().forEach(spec -> {
            long hash = resourceHashOf(spec.serviceName(), spec.schemaUrl());
            hashByService.put(spec.serviceName(), hash);
            resourceRows.add(new ResourceRow(hash, spec.attributesJson(), spec.schemaUrl(), receivedAt));
        });
        List<SpanRow> spanRows = new ArrayList<>(spans.size());
        List<AttributeRow> attributeRows = new ArrayList<>();
        spans.values().forEach(spanWithService -> {
            Span span = spanWithService.span();
            spanRows.add(spanRow(spanWithService, hashByService.get(spanWithService.serviceName())));
            attributeRows.addAll(attributeRows(span));
        });
        return new IngestBatch(resourceRows, spanRows, attributeRows);
    }

    private SpanRow spanRow(SpanWithService spanWithService, long resourceHash) {
        Span span = spanWithService.span();
        return new SpanRow(
                receivedAt,
                span.start().toMicrosInstant(),
                span.spanId().value(),
                span.durationNanos(),
                span.parentSpanId() == null ? null : span.parentSpanId().value(),
                resourceHash,
                span.traceId().toUuid(),
                span.flags(),
                span.kind().code(),
                span.status().code().code(),
                spanWithService.serviceName(),
                span.name(),
                "",
                null,
                emptyToNull(span.status().message()),
                emptyToNull(span.traceState()),
                DroppedCounts.NONE.equals(span.dropped()) ? null : OtlpJson.droppedCounts(span.dropped()),
                null,
                OtlpJson.attributes(span.attributes()),
                span.events().isEmpty() ? null : OtlpJson.events(span.events()),
                span.links().isEmpty() ? null : OtlpJson.links(span.links()));
    }

    private List<AttributeRow> attributeRows(Span span) {
        List<AttributeRow> rows = new ArrayList<>();
        span.attributes().values().forEach((key, value) -> {
            if (searchableKeys.contains(key)) {
                IndexedValues.of(value, maxIndexedValueLength)
                        .forEach(form -> rows.add(new AttributeRow(
                                receivedAt,
                                span.start().toMicrosInstant(),
                                span.spanId().value(),
                                span.traceId().toUuid(),
                                key,
                                form)));
            }
        });
        return rows;
    }

    private static String emptyToNull(String value) {
        return value.isEmpty() ? null : value;
    }

    private record SpanKey(TraceId traceId, SpanId spanId) {}

    private record ResourceSpec(String serviceName, String attributesJson, String schemaUrl) {}
}
