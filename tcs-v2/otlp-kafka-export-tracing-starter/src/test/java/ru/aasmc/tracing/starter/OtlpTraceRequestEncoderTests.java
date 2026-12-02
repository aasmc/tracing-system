package ru.aasmc.tracing.starter;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.starter.SpanDataFixtures.AUTH_SERVICE;
import static ru.aasmc.tracing.starter.SpanDataFixtures.CHILD_SPAN;
import static ru.aasmc.tracing.starter.SpanDataFixtures.END_NANOS;
import static ru.aasmc.tracing.starter.SpanDataFixtures.EVENT_NANOS;
import static ru.aasmc.tracing.starter.SpanDataFixtures.GATEWAY;
import static ru.aasmc.tracing.starter.SpanDataFixtures.JDBC_SCOPE;
import static ru.aasmc.tracing.starter.SpanDataFixtures.LINKED_SPAN;
import static ru.aasmc.tracing.starter.SpanDataFixtures.LINKED_TRACE;
import static ru.aasmc.tracing.starter.SpanDataFixtures.OTHER_RESOURCE_SPAN;
import static ru.aasmc.tracing.starter.SpanDataFixtures.ROOT_SPAN;
import static ru.aasmc.tracing.starter.SpanDataFixtures.START_NANOS;
import static ru.aasmc.tracing.starter.SpanDataFixtures.TRACE_FIRST_FACTOR;
import static ru.aasmc.tracing.starter.SpanDataFixtures.WEB_SCOPE;

import com.google.protobuf.ByteString;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import io.opentelemetry.proto.trace.v1.Span;
import io.opentelemetry.proto.trace.v1.Status;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class OtlpTraceRequestEncoderTests {

    private static final HexFormat HEX = HexFormat.of();

    @Test
    @DisplayName("каждое поле спана переживает кодирование в запрос экспорта OTLP")
    void given_spanWithEveryField_when_encoded_then_decodedRequestEqualsInput() throws Exception {
        ExportTraceServiceRequest request = ExportTraceServiceRequest.parseFrom(
                OtlpTraceRequestEncoder.encode(List.of(SpanDataFixtures.rootSpanWithEveryField())));

        ResourceSpans resourceSpans = request.getResourceSpans(0);
        assertThat(attributes(resourceSpans.getResource().getAttributesList())
                        .get("service.name")
                        .getStringValue())
                .isEqualTo("idp-gateway");
        assertThat(resourceSpans.getSchemaUrl()).isEqualTo(GATEWAY.getSchemaUrl());
        ScopeSpans scopeSpans = resourceSpans.getScopeSpans(0);
        assertThat(scopeSpans.getScope().getName()).isEqualTo(WEB_SCOPE.getName());
        assertThat(scopeSpans.getScope().getVersion()).isEqualTo("1.0");
        assertThat(scopeSpans.getSchemaUrl()).isEqualTo(WEB_SCOPE.getSchemaUrl());
        assertThat(attributes(scopeSpans.getScope().getAttributesList())
                        .get("scope.kind")
                        .getStringValue())
                .isEqualTo("server");

        Span span = scopeSpans.getSpans(0);
        assertThat(hex(span.getTraceId())).isEqualTo(TRACE_FIRST_FACTOR);
        assertThat(hex(span.getSpanId())).isEqualTo(ROOT_SPAN);
        assertThat(span.getParentSpanId().isEmpty()).isTrue();
        assertThat(span.getTraceState()).isEqualTo("vendor=idp");
        assertThat(span.getFlags() & 0xff).isEqualTo(1);
        assertThat(span.getName()).isEqualTo("POST /login/first-factor");
        assertThat(span.getKind()).isEqualTo(Span.SpanKind.SPAN_KIND_SERVER);
        assertThat(span.getStartTimeUnixNano()).isEqualTo(START_NANOS);
        assertThat(span.getEndTimeUnixNano()).isEqualTo(END_NANOS);
        assertThat(span.getStatus().getCode()).isEqualTo(Status.StatusCode.STATUS_CODE_ERROR);
        assertThat(span.getStatus().getMessage()).isEqualTo("OTP expired");
        assertThat(span.getDroppedAttributesCount()).isEqualTo(2);
        assertThat(span.getDroppedEventsCount()).isEqualTo(2);
        assertThat(span.getDroppedLinksCount()).isZero();

        Map<String, AnyValue> attributes = attributes(span.getAttributesList());
        assertThat(attributes).hasSize(8);
        assertThat(attributes.get("user_id").getStringValue()).isEqualTo("u-42");
        assertThat(attributes.get("cache.hit").getBoolValue()).isTrue();
        assertThat(attributes.get("otp.attempt").getIntValue()).isEqualTo(Long.MAX_VALUE);
        assertThat(attributes.get("ratio").getDoubleValue()).isEqualTo(3.0);
        assertThat(attributes.get("roles").getArrayValue().getValuesList())
                .extracting(AnyValue::getStringValue)
                .containsExactly("admin", "user");
        assertThat(attributes.get("flags").getArrayValue().getValuesList())
                .extracting(AnyValue::getBoolValue)
                .containsExactly(true, false);
        assertThat(attributes.get("codes").getArrayValue().getValuesList())
                .extracting(AnyValue::getIntValue)
                .containsExactly(1L, -2L);
        assertThat(attributes.get("weights").getArrayValue().getValues(0).getDoubleValue())
                .isEqualTo(1.5);
        assertThat(attributes.get("weights").getArrayValue().getValues(1).getDoubleValue())
                .isNaN();

        Span.Event event = span.getEvents(0);
        assertThat(event.getName()).isEqualTo("exception");
        assertThat(event.getTimeUnixNano()).isEqualTo(EVENT_NANOS);
        assertThat(attributes(event.getAttributesList()).get("exception.type").getStringValue())
                .isEqualTo("OtpExpired");
        Span.Link link = span.getLinks(0);
        assertThat(hex(link.getTraceId())).isEqualTo(LINKED_TRACE);
        assertThat(hex(link.getSpanId())).isEqualTo(LINKED_SPAN);
        assertThat(attributes(link.getAttributesList()).get("link.reason").getStringValue())
                .isEqualTo("retry");
    }

    @Test
    @DisplayName("спаны группируются по ресурсу, а внутри ресурса — по области видимости")
    void given_spansOfTwoResourcesAndTwoScopes_when_encoded_then_groupedByResourceThenScope() throws Exception {
        SpanData root = SpanDataFixtures.rootSpanWithEveryField();
        SpanData child = SpanDataFixtures.span(
                TRACE_FIRST_FACTOR, CHILD_SPAN, ROOT_SPAN, GATEWAY, JDBC_SCOPE, Attributes.empty());
        SpanData otherResource = SpanDataFixtures.span(
                TRACE_FIRST_FACTOR, OTHER_RESOURCE_SPAN, ROOT_SPAN, AUTH_SERVICE, WEB_SCOPE, Attributes.empty());

        ExportTraceServiceRequest request = ExportTraceServiceRequest.parseFrom(
                OtlpTraceRequestEncoder.encode(List.of(root, child, otherResource)));

        assertThat(request.getResourceSpansList()).hasSize(2);
        ResourceSpans gateway = resource(request, "idp-gateway");
        assertThat(gateway.getScopeSpansList())
                .extracting(scope -> scope.getScope().getName())
                .containsExactlyInAnyOrder(WEB_SCOPE.getName(), JDBC_SCOPE.getName());
        Span jdbcSpan = gateway.getScopeSpansList().stream()
                .filter(scope -> scope.getScope().getName().equals(JDBC_SCOPE.getName()))
                .findFirst()
                .orElseThrow()
                .getSpans(0);
        assertThat(hex(jdbcSpan.getSpanId())).isEqualTo(CHILD_SPAN);
        assertThat(hex(jdbcSpan.getParentSpanId())).isEqualTo(ROOT_SPAN);
        ResourceSpans auth = resource(request, "idp-auth-service");
        assertThat(auth.getScopeSpansList()).hasSize(1);
        assertThat(hex(auth.getScopeSpans(0).getSpans(0).getSpanId())).isEqualTo(OTHER_RESOURCE_SPAN);
    }

    @Test
    @DisplayName("отсутствие спанов кодируется пустым запросом экспорта")
    void given_noSpans_when_encoded_then_emptyRequest() throws Exception {
        byte[] bytes = OtlpTraceRequestEncoder.encode(List.of());

        assertThat(ExportTraceServiceRequest.parseFrom(bytes).getResourceSpansList())
                .isEmpty();
    }

    private static ResourceSpans resource(ExportTraceServiceRequest request, String serviceName) {
        return request.getResourceSpansList().stream()
                .filter(r -> attributes(r.getResource().getAttributesList())
                        .get("service.name")
                        .getStringValue()
                        .equals(serviceName))
                .findFirst()
                .orElseThrow();
    }

    private static Map<String, AnyValue> attributes(List<KeyValue> keyValues) {
        return keyValues.stream().collect(Collectors.toMap(KeyValue::getKey, KeyValue::getValue));
    }

    private static String hex(ByteString bytes) {
        return HEX.formatHex(bytes.toByteArray());
    }
}
