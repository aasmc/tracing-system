package ru.aasmc.tracing.collector.ingest.decode;

import com.google.protobuf.InvalidProtocolBufferException;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import io.opentelemetry.proto.trace.v1.Span;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.domain.DomainViolationException;
import ru.aasmc.tracing.collector.domain.ViolationCode;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue;
import ru.aasmc.tracing.collector.domain.attribute.Attributes;
import ru.aasmc.tracing.collector.domain.trace.EpochNanos;
import ru.aasmc.tracing.collector.domain.trace.InstrumentationScope;
import ru.aasmc.tracing.collector.domain.trace.Resource;
import ru.aasmc.tracing.collector.domain.trace.SpanEvent;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.SpanKind;
import ru.aasmc.tracing.collector.domain.trace.SpanLink;
import ru.aasmc.tracing.collector.domain.trace.SpanStatus;
import ru.aasmc.tracing.collector.domain.trace.StatusCode;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * Разбирает значение записи {@code otlp-traces} — protobuf-сообщение {@code ExportTraceServiceRequest} — в доменные
 * типы и проверяет его.
 *
 * <p>Правила валидации — инварианты OTLP, поэтому зафиксированы в коде, а не в настройках: у каждого спана
 * {@code trace_id} ровно 16 байт и не все нули, {@code span_id} ровно 8 байт и не нулевой, {@code parent_span_id}
 * пустой или 8 байт, конец не раньше начала. Нарушение любого правила отклоняет всю запись
 * ({@link DecodedRecord.Rejected}) — частичного принятия нет. Запрос без спанов валиден и ничего не записывает.
 *
 * <p>Ключ записи не проверяется и не используется: идентификаторы берутся только из полезной нагрузки.
 * Нераспознанные коды вида спана и статуса (более новый продюсер) отказом не считаются — домен отображает их в
 * значения по умолчанию. Ссылка с недопустимым контекстом (нулевые или короткие идентификаторы) не хранится и
 * прибавляется к счётчику потерянных ссылок спана.
 */
public final class OtlpRecordDecoder {

    /**
     * Разбирает и проверяет одну запись.
     *
     * @param value байты значения записи или {@code null} (томбстоун)
     * @return разобранная запись либо причина отказа; исключения наружу не выходят — нечитаемые и отсутствующие
     *     байты дают {@link RejectionReason#UNDECODABLE}
     */
    public DecodedRecord decode(byte @Nullable [] value) {
        if (value == null) {
            return new DecodedRecord.Rejected(RejectionReason.UNDECODABLE, "record value is null");
        }
        ExportTraceServiceRequest request;
        try {
            request = ExportTraceServiceRequest.parseFrom(value);
        } catch (InvalidProtocolBufferException e) {
            return new DecodedRecord.Rejected(RejectionReason.UNDECODABLE, e.getMessage());
        }
        try {
            return new DecodedRecord.Accepted(mapRequest(request));
        } catch (RejectedRecord e) {
            return new DecodedRecord.Rejected(e.reason, e.getMessage());
        }
    }

    private static List<DecodedResourceSpans> mapRequest(ExportTraceServiceRequest request) {
        List<DecodedResourceSpans> resourceSpans = new ArrayList<>();
        for (io.opentelemetry.proto.trace.v1.ResourceSpans protoResourceSpans : request.getResourceSpansList()) {
            io.opentelemetry.proto.resource.v1.Resource protoResource = protoResourceSpans.getResource();
            Resource resource =
                    new Resource(mapAttributes(protoResource.getAttributesList()), protoResourceSpans.getSchemaUrl());
            List<DecodedScopeSpans> scopes = new ArrayList<>();
            for (ScopeSpans protoScopeSpans : protoResourceSpans.getScopeSpansList()) {
                scopes.add(mapScopeSpans(protoScopeSpans));
            }
            resourceSpans.add(new DecodedResourceSpans(resource, protoResource.toByteArray(), scopes));
        }
        return resourceSpans;
    }

    private static DecodedScopeSpans mapScopeSpans(ScopeSpans protoScopeSpans) {
        io.opentelemetry.proto.common.v1.InstrumentationScope protoScope = protoScopeSpans.getScope();
        InstrumentationScope scope = new InstrumentationScope(
                protoScope.getName(), protoScope.getVersion(), mapAttributes(protoScope.getAttributesList()));
        List<ru.aasmc.tracing.collector.domain.trace.Span> spans = new ArrayList<>();
        for (Span protoSpan : protoScopeSpans.getSpansList()) {
            spans.add(mapSpan(protoSpan));
        }
        return new DecodedScopeSpans(scope, spans);
    }

    private static ru.aasmc.tracing.collector.domain.trace.Span mapSpan(Span protoSpan) {
        byte[] traceId = protoSpan.getTraceId().toByteArray();
        byte[] spanId = protoSpan.getSpanId().toByteArray();
        byte[] parentSpanId = protoSpan.getParentSpanId().toByteArray();
        if (traceId.length != 16 || allZero(traceId) || spanId.length != 8 || allZero(spanId)) {
            throw new RejectedRecord(RejectionReason.INVALID_ID, "span ids must be 16/8 non-zero bytes");
        }
        if (parentSpanId.length != 0 && parentSpanId.length != 8) {
            throw new RejectedRecord(RejectionReason.INVALID_ID, "parent span id must be empty or 8 bytes");
        }
        long startNanos = protoSpan.getStartTimeUnixNano();
        long endNanos = protoSpan.getEndTimeUnixNano();
        if (startNanos < 0 || endNanos < startNanos) {
            throw new RejectedRecord(RejectionReason.INVALID_TIME, "span ends before it starts");
        }
        List<SpanLink> links = new ArrayList<>();
        long invalidLinks = 0;
        for (io.opentelemetry.proto.trace.v1.Span.Link protoLink : protoSpan.getLinksList()) {
            byte[] linkTraceId = protoLink.getTraceId().toByteArray();
            byte[] linkSpanId = protoLink.getSpanId().toByteArray();
            if (linkTraceId.length != 16 || allZero(linkTraceId) || linkSpanId.length != 8 || allZero(linkSpanId)) {
                invalidLinks++;
                continue;
            }
            links.add(new SpanLink(
                    TraceId.fromBytes(linkTraceId),
                    SpanId.fromBytes(linkSpanId),
                    protoLink.getTraceState(),
                    mapAttributes(protoLink.getAttributesList()),
                    Integer.toUnsignedLong(protoLink.getDroppedAttributesCount())));
        }
        try {
            return new ru.aasmc.tracing.collector.domain.trace.Span(
                    TraceId.fromBytes(traceId),
                    SpanId.fromBytes(spanId),
                    SpanId.parentFromBytes(parentSpanId).orElse(null),
                    protoSpan.getName(),
                    SpanKind.fromCode(protoSpan.getKindValue()),
                    new EpochNanos(startNanos),
                    new EpochNanos(endNanos),
                    new SpanStatus(
                            StatusCode.fromCode(protoSpan.getStatus().getCodeValue()),
                            protoSpan.getStatus().getMessage()),
                    protoSpan.getFlags(),
                    protoSpan.getTraceState(),
                    mapAttributes(protoSpan.getAttributesList()),
                    mapEvents(protoSpan),
                    links,
                    new ru.aasmc.tracing.collector.domain.trace.DroppedCounts(
                            Integer.toUnsignedLong(protoSpan.getDroppedAttributesCount()),
                            Integer.toUnsignedLong(protoSpan.getDroppedEventsCount()),
                            Integer.toUnsignedLong(protoSpan.getDroppedLinksCount()) + invalidLinks));
        } catch (DomainViolationException e) {
            throw new RejectedRecord(
                    e.code() == ViolationCode.INVALID_TIME ? RejectionReason.INVALID_TIME : RejectionReason.INVALID_ID,
                    e.getMessage());
        }
    }

    private static List<SpanEvent> mapEvents(Span protoSpan) {
        List<SpanEvent> events = new ArrayList<>();
        for (io.opentelemetry.proto.trace.v1.Span.Event protoEvent : protoSpan.getEventsList()) {
            events.add(new SpanEvent(
                    protoEvent.getName(),
                    new EpochNanos(protoEvent.getTimeUnixNano()),
                    mapAttributes(protoEvent.getAttributesList()),
                    Integer.toUnsignedLong(protoEvent.getDroppedAttributesCount())));
        }
        return events;
    }

    private static Attributes mapAttributes(List<KeyValue> protoAttributes) {
        LinkedHashMap<String, AttributeValue> values = new LinkedHashMap<>();
        for (KeyValue protoAttribute : protoAttributes) {
            values.put(protoAttribute.getKey(), mapValue(protoAttribute.getValue()));
        }
        return new Attributes(values);
    }

    private static AttributeValue mapValue(AnyValue value) {
        return switch (value.getValueCase()) {
            case STRING_VALUE -> new AttributeValue.StringValue(value.getStringValue());
            case BOOL_VALUE -> new AttributeValue.BoolValue(value.getBoolValue());
            case INT_VALUE -> new AttributeValue.IntValue(value.getIntValue());
            case DOUBLE_VALUE -> new AttributeValue.DoubleValue(value.getDoubleValue());
            case ARRAY_VALUE ->
                new AttributeValue.ArrayValue(value.getArrayValue().getValuesList().stream()
                        .map(OtlpRecordDecoder::mapValue)
                        .toList());
            case KVLIST_VALUE ->
                new AttributeValue.KeyValueListValue(
                        mapAttributes(value.getKvlistValue().getValuesList()));
            case BYTES_VALUE ->
                new AttributeValue.BytesValue(value.getBytesValue().toByteArray());
            // неустановленное значение и интернированные строки (STRING_VALUE_STRINDEX, таблицы строк мы не
            // ведём) хранятся как пустое значение
            case VALUE_NOT_SET, STRING_VALUE_STRINDEX -> new AttributeValue.EmptyValue();
        };
    }

    private static boolean allZero(byte[] bytes) {
        for (byte b : bytes) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }

    private static final class RejectedRecord extends RuntimeException {

        private final RejectionReason reason;

        RejectedRecord(RejectionReason reason, String detail) {
            super(detail);
            this.reason = reason;
        }
    }
}
