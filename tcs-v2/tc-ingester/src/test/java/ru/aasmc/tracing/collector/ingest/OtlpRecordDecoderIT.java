package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.domain.trace.SpanKind;
import ru.aasmc.tracing.collector.ingest.decode.DecodedRecord;
import ru.aasmc.tracing.collector.ingest.decode.DecodedResourceSpans;
import ru.aasmc.tracing.collector.ingest.decode.OtlpRecordDecoder;
import ru.aasmc.tracing.collector.testmodel.domain.IdpScenario;
import ru.aasmc.tracing.collector.testmodel.ingest.IdpOtlpRecords;
import ru.aasmc.tracing.collector.testmodel.ingest.InvalidRecords;
import ru.aasmc.tracing.collector.testmodel.ingest.OtlpRecords;

/** Разбор и валидация записей {@code otlp-traces}: золотые записи стартера и отравленные записи фабрики. */
@IngesterIT
class OtlpRecordDecoderIT {

    private static final Map<String, String> EXPECTED_SERVICE = Map.of(
            "idp-t1-first-factor", "idp-auth-service",
            "idp-t2-second-factor", "idp-auth-service",
            "idp-t3-token", "book-store-service");
    private static final Map<String, String> EXPECTED_SPAN_NAME = Map.of(
            "idp-t1-first-factor", "POST /login/first-factor",
            "idp-t2-second-factor", "POST /login/second-factor",
            "idp-t3-token", "POST /oauth/token");

    private final OtlpRecordDecoder decoder;

    @Autowired
    OtlpRecordDecoderIT(OtlpRecordDecoder decoder) {
        this.decoder = decoder;
    }

    @Test
    @DisplayName(
            "золотые записи стартера разбираются со всеми полями: идентификаторы, времена, атрибуты, ресурс и область видимости")
    void given_goldenIdpRecords_when_decode_then_allFieldsPresent() {
        for (IdpOtlpRecords.Golden golden : IdpOtlpRecords.all()) {
            DecodedRecord decoded = decoder.decode(golden.record().value());

            assertThat(decoded).as(golden.name()).isInstanceOf(DecodedRecord.Accepted.class);
            DecodedRecord.Accepted accepted = (DecodedRecord.Accepted) decoded;
            assertThat(accepted.resourceSpans()).as(golden.name()).hasSize(1);
            DecodedResourceSpans resourceSpans = accepted.resourceSpans().getFirst();
            assertThat(resourceSpans.resource().serviceName()).isEqualTo(EXPECTED_SERVICE.get(golden.name()));
            assertThat(resourceSpans.resource().schemaUrl()).isEmpty();
            assertThat(resourceSpans.encodedResource()).isNotEmpty();
            assertThat(resourceSpans.scopes()).hasSize(1);
            assertThat(resourceSpans.scopes().getFirst().scope().name()).isEqualTo("ru.aasmc.idp");

            List<Span> spans = resourceSpans.scopes().getFirst().spans();
            assertThat(spans).hasSize(1);
            Span span = spans.getFirst();
            assertThat(span.traceId().toHex()).isEqualTo(golden.traceIdHex());
            assertThat(span.name()).isEqualTo(EXPECTED_SPAN_NAME.get(golden.name()));
            assertThat(span.kind()).isEqualTo(SpanKind.SERVER);
            assertThat(span.parentSpanId()).isEmpty();
            assertThat(span.durationNanos()).isEqualTo(5_000_000L);
            Instant expectedStart = IdpScenario.allStored().stream()
                    .filter(correlation -> correlation.traceId().toHex().equals(golden.traceIdHex()))
                    .findFirst()
                    .orElseThrow()
                    .spanStart();
            assertThat(span.start().toInstant()).isEqualTo(expectedStart);
            IdpScenario.allStored().stream()
                    .filter(correlation -> correlation.traceId().toHex().equals(golden.traceIdHex()))
                    .forEach(correlation -> assertThat(span.attributes().get(correlation.key()))
                            .as("attribute %s of %s", correlation.key(), golden.name())
                            .contains(new AttributeValue.StringValue(correlation.value())));
        }
    }

    @Test
    @DisplayName("каждая отравленная запись отклоняется со своей причиной")
    void given_invalidRecords_when_decode_then_rejectedWithExpectedReason() {
        for (InvalidRecords.Invalid invalid : InvalidRecords.all()) {
            DecodedRecord decoded = decoder.decode(invalid.record().value());

            assertThat(decoded).as(invalid.name()).isInstanceOf(DecodedRecord.Rejected.class);
            assertThat(((DecodedRecord.Rejected) decoded).reason())
                    .as(invalid.name())
                    .isEqualTo(invalid.expectedReason());
        }
    }

    @Test
    @DisplayName("запись со всеми типами значений, событиями, ссылками и статусом разбирается в полный доменный спан")
    void given_richRecord_when_decode_then_everyValueTypeMapped() {
        com.google.protobuf.ByteString bytes = com.google.protobuf.ByteString.copyFrom(
                java.util.HexFormat.of().parseHex("cc410000000000000000000000000001"));
        com.google.protobuf.ByteString spanBytes =
                com.google.protobuf.ByteString.copyFrom(java.util.HexFormat.of().parseHex("cc41000000000001"));
        io.opentelemetry.proto.common.v1.AnyValue kvlist = io.opentelemetry.proto.common.v1.AnyValue.newBuilder()
                .setKvlistValue(io.opentelemetry.proto.common.v1.KeyValueList.newBuilder()
                        .addValues(io.opentelemetry.proto.common.v1.KeyValue.newBuilder()
                                .setKey("inner")
                                .setValue(io.opentelemetry.proto.common.v1.AnyValue.newBuilder()
                                        .setStringValue("x"))))
                .build();
        io.opentelemetry.proto.trace.v1.Span protoSpan = io.opentelemetry.proto.trace.v1.Span.newBuilder()
                .setTraceId(bytes)
                .setSpanId(spanBytes)
                .setParentSpanId(com.google.protobuf.ByteString.copyFrom(
                        java.util.HexFormat.of().parseHex("cc41000000000002")))
                .setName("rich")
                .setKindValue(3)
                .setStartTimeUnixNano(1_764_316_800_000_000_000L)
                .setEndTimeUnixNano(1_764_316_800_500_000_000L)
                .setTraceState("vendor=1")
                .setStatus(io.opentelemetry.proto.trace.v1.Status.newBuilder()
                        .setCode(io.opentelemetry.proto.trace.v1.Status.StatusCode.STATUS_CODE_ERROR)
                        .setMessage("boom"))
                .addAttributes(attribute(
                        "s",
                        io.opentelemetry.proto.common.v1.AnyValue.newBuilder().setStringValue("text")))
                .addAttributes(attribute(
                        "b",
                        io.opentelemetry.proto.common.v1.AnyValue.newBuilder().setBoolValue(true)))
                .addAttributes(attribute(
                        "i",
                        io.opentelemetry.proto.common.v1.AnyValue.newBuilder().setIntValue(42)))
                .addAttributes(attribute(
                        "d",
                        io.opentelemetry.proto.common.v1.AnyValue.newBuilder().setDoubleValue(2.5)))
                .addAttributes(attribute(
                        "arr",
                        io.opentelemetry.proto.common.v1.AnyValue.newBuilder()
                                .setArrayValue(io.opentelemetry.proto.common.v1.ArrayValue.newBuilder()
                                        .addValues(io.opentelemetry.proto.common.v1.AnyValue.newBuilder()
                                                .setStringValue("x")))))
                .addAttributes(attribute("kv", kvlist.toBuilder()))
                .addAttributes(attribute(
                        "bin",
                        io.opentelemetry.proto.common.v1.AnyValue.newBuilder()
                                .setBytesValue(com.google.protobuf.ByteString.copyFrom(new byte[] {1, 2}))))
                .addAttributes(attribute("empty", io.opentelemetry.proto.common.v1.AnyValue.newBuilder()))
                .addEvents(io.opentelemetry.proto.trace.v1.Span.Event.newBuilder()
                        .setName("ev")
                        .setTimeUnixNano(1_764_316_800_100_000_000L)
                        .setDroppedAttributesCount(2))
                .addLinks(io.opentelemetry.proto.trace.v1.Span.Link.newBuilder()
                        .setTraceId(bytes)
                        .setSpanId(spanBytes)
                        .setTraceState("link=1"))
                .addLinks(io.opentelemetry.proto.trace.v1.Span.Link.newBuilder()) // нулевой контекст: не хранится
                .setDroppedAttributesCount(1)
                .build();
        byte[] value = io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(io.opentelemetry.proto.trace.v1.ResourceSpans.newBuilder()
                        .addScopeSpans(io.opentelemetry.proto.trace.v1.ScopeSpans.newBuilder()
                                .addSpans(protoSpan)))
                .build()
                .toByteArray();

        DecodedRecord decoded = decoder.decode(value);

        assertThat(decoded).isInstanceOf(DecodedRecord.Accepted.class);
        ru.aasmc.tracing.collector.domain.trace.Span span = ((DecodedRecord.Accepted) decoded)
                .resourceSpans()
                .getFirst()
                .scopes()
                .getFirst()
                .spans()
                .getFirst();
        assertThat(span.kind()).isEqualTo(SpanKind.CLIENT);
        assertThat(span.parentSpanId()).isPresent();
        assertThat(span.traceState()).isEqualTo("vendor=1");
        assertThat(span.status().code().name()).isEqualTo("ERROR");
        assertThat(span.status().message()).isEqualTo("boom");
        assertThat(span.attributes().get("s")).contains(new AttributeValue.StringValue("text"));
        assertThat(span.attributes().get("b")).contains(new AttributeValue.BoolValue(true));
        assertThat(span.attributes().get("i")).contains(new AttributeValue.IntValue(42));
        assertThat(span.attributes().get("d")).contains(new AttributeValue.DoubleValue(2.5));
        assertThat(span.attributes().get("arr"))
                .contains(new AttributeValue.ArrayValue(List.of(new AttributeValue.StringValue("x"))));
        assertThat(span.attributes().get("kv"))
                .contains(new AttributeValue.KeyValueListValue(
                        ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes()
                                .put("inner", "x")
                                .build()));
        assertThat(span.attributes().get("bin")).contains(new AttributeValue.BytesValue(new byte[] {1, 2}));
        assertThat(span.attributes().get("empty")).contains(new AttributeValue.EmptyValue());
        assertThat(span.events()).hasSize(1);
        assertThat(span.events().getFirst().droppedAttributes()).isEqualTo(2);
        assertThat(span.links()).hasSize(1);
        assertThat(span.links().getFirst().traceState()).isEqualTo("link=1");
        assertThat(span.dropped().attributes()).isEqualTo(1);
        assertThat(span.dropped().links()).isEqualTo(1);
    }

    @Test
    @DisplayName("двойной разбор одних байтов даёт равные записи; разные записи различаются")
    void given_sameBytes_when_decodeTwice_then_equalRecords() {
        byte[] first = IdpOtlpRecords.all().getFirst().record().value();
        byte[] second = IdpOtlpRecords.all().get(1).record().value();

        DecodedRecord one = decoder.decode(first);
        DecodedRecord again = decoder.decode(first);

        assertThat(one).isEqualTo(again);
        assertThat(one.hashCode()).isEqualTo(again.hashCode());
        assertThat(one).isNotEqualTo(decoder.decode(second));
        assertThat(((DecodedRecord.Accepted) one).resourceSpans().getFirst().encodedResource())
                .isEqualTo(((DecodedRecord.Accepted) again)
                        .resourceSpans()
                        .getFirst()
                        .encodedResource());
    }

    private static io.opentelemetry.proto.common.v1.KeyValue attribute(
            String key, io.opentelemetry.proto.common.v1.AnyValue.Builder value) {
        return io.opentelemetry.proto.common.v1.KeyValue.newBuilder()
                .setKey(key)
                .setValue(value)
                .build();
    }

    @Test
    @DisplayName("пустой запрос экспорта принимается и не несёт спанов")
    void given_emptyRequest_when_decode_then_acceptedWithoutSpans() {
        DecodedRecord decoded = decoder.decode(
                OtlpRecords.emptyRequest(Instant.parse("2026-11-28T09:20:00Z")).value());

        assertThat(decoded).isInstanceOf(DecodedRecord.Accepted.class);
        assertThat(((DecodedRecord.Accepted) decoded).resourceSpans()).isEmpty();
    }
}
