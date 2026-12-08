package ru.aasmc.tracing.collector.opensearch.codec;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder.aBatch;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.domain.trace.SpanLink;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.AttributeRow;
import ru.aasmc.tracing.collector.persistence.IngestBatch;
import ru.aasmc.tracing.collector.persistence.ResourceRow;
import ru.aasmc.tracing.collector.persistence.SpanRow;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;

class OpenSearchDocumentMapperIT {

    private static final Instant RECEIVED = Instant.parse("2026-12-08T10:15:30.123456789Z");
    private static final Instant START = Instant.parse("2026-12-08T10:15:00.654321Z");
    private static final UUID TRACE_UUID = new UUID(-1L, 1L);
    private static final String ATTRIBUTES_JSON = """
            {"intMin":-9223372036854775808,"intMax":9223372036854775807,"doubleThree":3.0,
            "tiny":0.00001,"notANumber":"NaN","posInf":"Infinity","empty":null,
            "kvlist":[{"key":"bytes","value":{"bytesValue":"AAEC"}}]}
            """;

    private final OpenSearchDocumentMapper mapper = new OpenSearchDocumentMapper();

    @Test
    @DisplayName("Все поля rows и JSON проходят round-trip, unsigned IDs и end_time сохраняются")
    void given_fullRows_when_mappedAndRestored_then_allFieldsAndUnsignedBitsSurvive() {
        SpanRow row = spanRow(RECEIVED, START, 123456789, ATTRIBUTES_JSON);
        AttributeRow attribute = new AttributeRow(RECEIVED, START, row.spanId(), row.traceId(), "key", "value");
        ResourceRow resource = new ResourceRow(row.resourceHash(), ATTRIBUTES_JSON, "schema://resource", RECEIVED);

        SpanDocument span = mapper.span(row);
        AttributeDocument attributeDocument = mapper.attribute(attribute, row.resourceHash());
        ResourceDocument resourceDocument = mapper.resource(resource);

        assertThat(normalize(span.toRow())).isEqualTo(normalize(row));
        assertThat(SpanDocument.fromJson(span.toJson())).isEqualTo(span);
        assertThat(ResourceDocument.fromJson(resourceDocument.toJson())).isEqualTo(resourceDocument);
        assertThat(attributeDocument.toRow()).isEqualTo(attribute);
        assertThat(normalize(resourceDocument.toRow())).isEqualTo(normalize(resource));
        assertThat(span.schemaVersion()).isEqualTo(1);
        assertThat(span.endTime()).isEqualTo(START.plusNanos(123456789));
        assertThat(span.contentHash()).hasSize(64).matches("[0-9a-f]+");
        assertThat(attributeDocument.contentHash()).hasSize(64);
        assertThat(resourceDocument.contentHash()).hasSize(64);
        assertThat(span.traceId()).isEqualTo("ffffffffffffffff0000000000000001");
        assertThat(span.spanId()).isEqualTo("8000000000000001");
        assertThat(span.resourceHash()).isEqualTo("8000000000000002");
        assertThat(span.toJson().get("_seq_no")).isNull();
        assertThat(span.toJson().get("_version")).isNull();
        assertThat(span.toJson().get("pit")).isNull();
        assertThat(DocumentIds.spanId(span.spanId()).value()).isEqualTo(Long.MIN_VALUE + 1);
        assertThat(DocumentIds.resourceHash(span.resourceHash()).value()).isEqualTo(Long.MIN_VALUE + 2);
        assertThat(DocumentIds.traceId(span.traceId()).toUuid()).isEqualTo(TRACE_UUID);
    }

    @Test
    @DisplayName("Формы EncodingsIT: int64, double, null, kvlist, bytes и отсутствие flags ссылки сохраняются")
    void given_encodingFixture_when_mapped_then_jsonTypesAndSourceSemanticsSurvive() {
        Instant day = Instant.parse("2038-01-01T00:00:00Z");
        TraceId traceId = DomainIds.traceId("ffffffffffffffff0000000000000001");
        Span span = aSpan().traceId(traceId)
                .spanId("f0000000000000aa")
                .name("encodings")
                .start(day.plusSeconds(30))
                .attributes(attributes()
                        .put("intThree", new AttributeValue.IntValue(3))
                        .put("doubleThree", new AttributeValue.DoubleValue(3.0))
                        .put("intMin", new AttributeValue.IntValue(Long.MIN_VALUE))
                        .put("intMax", new AttributeValue.IntValue(Long.MAX_VALUE))
                        .put("tiny", new AttributeValue.DoubleValue(1.0E-5))
                        .put("notANumber", new AttributeValue.DoubleValue(Double.NaN))
                        .put("posInf", new AttributeValue.DoubleValue(Double.POSITIVE_INFINITY))
                        .put("empty", new AttributeValue.EmptyValue())
                        .build())
                .links(List.of(new SpanLink(
                        DomainIds.traceId("cc180000000000000000000000000001"),
                        DomainIds.spanId("cc18000000000001"),
                        "vendor=9",
                        attributes().put("link.kind", "follows").build(),
                        0)))
                .build();
        IngestBatch batch = aBatch().receivedAt(day.plus(Duration.ofMinutes(10)))
                .span(span, "encodings-svc")
                .build();

        SpanDocument document = mapper.span(batch.spans().getFirst());

        assertThat(document.attributes().get("intThree").intValue()).isEqualTo(3);
        assertThat(document.attributes().get("doubleThree").numberValue().doubleValue())
                .isEqualTo(3.0);
        assertThat(document.attributes().get("doubleThree").toString()).contains(".");
        assertThat(document.attributes().get("intMin").bigIntegerValue()).isEqualTo(BigInteger.valueOf(Long.MIN_VALUE));
        assertThat(document.attributes().get("intMax").bigIntegerValue()).isEqualTo(BigInteger.valueOf(Long.MAX_VALUE));
        assertThat(document.attributes().get("tiny").decimalValue()).isEqualByComparingTo("0.00001");
        assertThat(document.attributes().get("empty").isNull()).isTrue();
        assertThat(document.attributes().get("notANumber").stringValue()).isEqualTo("NaN");
        assertThat(document.attributes().get("posInf").stringValue()).isEqualTo("Infinity");
        assertThat(document.links().get(0).get("traceId").stringValue()).isEqualTo("cc180000000000000000000000000001");
        assertThat(document.links().get(0).has("flags")).isFalse();
        assertThat(normalize(document.toRow()))
                .isEqualTo(normalize(batch.spans().getFirst()));
    }

    @Test
    @DisplayName("Natural IDs детерминированы и SHA-256 атрибута всегда меньше 512-byte лимита")
    void given_sameRows_when_mappedTwice_then_idsAndHashesAreDeterministic() {
        SpanRow row = spanRow(RECEIVED, START, 1, ATTRIBUTES_JSON);
        AttributeRow attribute =
                new AttributeRow(RECEIVED, START, row.spanId(), row.traceId(), "key".repeat(1000), "value");

        SpanDocument first = mapper.span(row);
        SpanDocument second = mapper.span(row);

        assertThat(DocumentIds.span(row))
                .isEqualTo("ffffffffffffffff0000000000000001:8000000000000001:" + RECEIVED.toEpochMilli());
        assertThat(first.contentHash()).isEqualTo(second.contentHash());
        assertThat(DocumentIds.attribute(attribute)).hasSize(64);
        assertThat(DocumentIds.resource(new ResourceRow(row.resourceHash(), "{}", null, RECEIVED)))
                .isEqualTo("8000000000000002");
    }

    @Test
    @DisplayName("Одинаковые микросекунды start не мешают точному end и миллисекундному natural ID")
    void given_equalMicrosecondStarts_when_computed_then_preciseEndsAndMillisNaturalId() {
        SpanRow first = spanRow(RECEIVED, START, 1, ATTRIBUTES_JSON);
        SpanRow second = spanRow(RECEIVED, START, 999999999, ATTRIBUTES_JSON);

        assertThat(mapper.span(first).endTime()).isBefore(mapper.span(second).endTime());
        assertThat(DocumentIds.span(first)).isEqualTo(DocumentIds.span(second));
        SpanRow subMillisecond = spanRow(RECEIVED.plusNanos(1_000), START, 1, ATTRIBUTES_JSON);
        assertThat(DocumentIds.span(first)).isEqualTo(DocumentIds.span(subMillisecond));
        assertThat(mapper.span(first).contentHash())
                .isNotEqualTo(mapper.span(subMillisecond).contentHash());
    }

    @Test
    @DisplayName("Порядок JSON-полей не меняет canonical content hash, а технические поля в него не входят")
    void given_sameJsonInDifferentOrder_when_hashed_then_hashIsCanonical() {
        SpanRow first = spanRow(RECEIVED, START, 1, "{\"b\":1,\"a\":2}");
        SpanRow second = spanRow(RECEIVED, START, 1, "{\"a\":2,\"b\":1}");

        assertThat(mapper.span(first).contentHash())
                .isEqualTo(mapper.span(second).contentHash());
        assertThat(mapper.span(first).toJson().has("_seq_no")).isFalse();
        assertThat(mapper.span(first).toJson().has("_version")).isFalse();
        assertThat(mapper.span(first).toJson().has("pit")).isFalse();
    }

    private static SpanRow normalize(SpanRow row) {
        return new SpanRow(
                row.receivedAt(),
                row.startTime(),
                row.spanId(),
                row.durationNanos(),
                row.parentSpanId(),
                row.resourceHash(),
                row.traceId(),
                row.flags(),
                row.kind(),
                row.statusCode(),
                row.serviceName(),
                row.name(),
                row.scopeName(),
                row.scopeVersion(),
                row.statusMessage(),
                row.traceState(),
                normalizeJson(row.droppedCountsJson()),
                normalizeJson(row.scopeAttributesJson()),
                normalizeJson(row.attributesJson()),
                normalizeJson(row.eventsJson()),
                normalizeJson(row.linksJson()));
    }

    private static ResourceRow normalize(ResourceRow row) {
        return new ResourceRow(row.hash(), normalizeJson(row.attributesJson()), row.schemaUrl(), row.seenAt());
    }

    private static String normalizeJson(String source) {
        return source == null ? null : OpenSearchDocumentMapper.json(source).toString();
    }

    private static SpanRow spanRow(Instant receivedAt, Instant startTime, long durationNanos, String attributesJson) {
        return new SpanRow(
                receivedAt,
                startTime,
                Long.MIN_VALUE + 1,
                durationNanos,
                -2L,
                Long.MIN_VALUE + 2,
                TRACE_UUID,
                255,
                5,
                2,
                "service",
                "operation",
                "scope",
                "1.2.3",
                "status",
                "vendor=state",
                "{\"dropped\":1}",
                "{\"scope\":true}",
                attributesJson,
                "[{\"timeUnixNano\":123}]",
                "[{\"traceId\":\"cc180000000000000000000000000001\"}]");
    }
}
