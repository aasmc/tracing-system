package ru.aasmc.tracing.collector.testmodel.ingest;

import com.google.protobuf.ByteString;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import io.opentelemetry.proto.trace.v1.Span;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.record.TimestampType;
import ru.aasmc.tracing.collector.ingest.decode.RejectionReason;

/**
 * Фабрика отравленных записей {@code otlp-traces}: каждая — валидная по форме Kafka-запись, которую декодер
 * обязан отклонить с определённой причиной. Битые по идентификаторам и времени записи собираются настоящим
 * protobuf-строителем, поэтому отклонять их можно только за нарушение инвариантов, а не за нечитаемость.
 */
public final class InvalidRecords {

    /** Отравленная запись и причина, с которой декодер обязан её отклонить. */
    public record Invalid(String name, ConsumerRecord<String, byte[]> record, RejectionReason expectedReason) {

        public Invalid {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(record, "record");
            Objects.requireNonNull(expectedReason, "expectedReason");
        }
    }

    private static final Instant TIMESTAMP = Instant.parse("2026-11-28T09:15:31.600Z");
    private static final String KEY = "0af7651916cd43dd8448eb211c80319c";
    private static final byte[] TRACE_ID = HexFormat.of().parseHex(KEY);
    private static final byte[] SPAN_ID = HexFormat.of().parseHex("00f067aa0ba902b7");
    private static final long START_NANOS = 1_764_316_800_000_000_000L;
    private static final long END_NANOS = START_NANOS + 1_000_000_000L;

    private InvalidRecords() {}

    /** Байты, не разбирающиеся как protobuf вообще. */
    public static Invalid garbageBytes() {
        return new Invalid("garbage-bytes", record(new byte[] {0x00, 0x01, 0x02, 0x03}), RejectionReason.UNDECODABLE);
    }

    /** Запись старого формата v1: JSON вместо OTLP/protobuf. */
    public static Invalid v1Json() {
        byte[] json =
                ("{\"traceId\":\"" + KEY + "\",\"spans\":[{\"name\":\"GET /\"}]}").getBytes(StandardCharsets.UTF_8);
        return new Invalid("v1-json", record(json), RejectionReason.UNDECODABLE);
    }

    /** Читаемый protobuf, но идентификатор трейса — 15 байт вместо 16. */
    public static Invalid shortTraceId() {
        byte[] fifteenBytes = HexFormat.of().parseHex("0af7651916cd43dd8448eb211c8031");
        return new Invalid(
                "short-trace-id",
                record(request(fifteenBytes, SPAN_ID, START_NANOS, END_NANOS)),
                RejectionReason.INVALID_ID);
    }

    /** Читаемый protobuf, но идентификатор спана — все нули. */
    public static Invalid zeroSpanId() {
        return new Invalid(
                "zero-span-id",
                record(request(TRACE_ID, new byte[8], START_NANOS, END_NANOS)),
                RejectionReason.INVALID_ID);
    }

    /** Читаемый protobuf с допустимыми идентификаторами, но конец спана раньше начала. */
    public static Invalid endBeforeStart() {
        return new Invalid(
                "end-before-start",
                record(request(TRACE_ID, SPAN_ID, END_NANOS, START_NANOS)),
                RejectionReason.INVALID_TIME);
    }

    /** Запись-томбстоун без значения: декодер обязан отклонить её, а не упасть. */
    public static Invalid nullValue() {
        return new Invalid("null-value", record(null), RejectionReason.UNDECODABLE);
    }

    /** Все отравленные записи фабрики. */
    public static List<Invalid> all() {
        return List.of(garbageBytes(), v1Json(), nullValue(), shortTraceId(), zeroSpanId(), endBeforeStart());
    }

    private static ConsumerRecord<String, byte[]> record(byte[] value) {
        return new ConsumerRecord<>(
                OtlpRecords.TOPIC,
                0,
                0L,
                TIMESTAMP.toEpochMilli(),
                TimestampType.CREATE_TIME,
                -1,
                value == null ? -1 : value.length,
                KEY,
                value,
                new RecordHeaders(),
                java.util.Optional.empty());
    }

    private static byte[] request(byte[] traceId, byte[] spanId, long startNanos, long endNanos) {
        return ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder()
                        .addScopeSpans(ScopeSpans.newBuilder()
                                .addSpans(Span.newBuilder()
                                        .setTraceId(ByteString.copyFrom(traceId))
                                        .setSpanId(ByteString.copyFrom(spanId))
                                        .setName("op")
                                        .setStartTimeUnixNano(startNanos)
                                        .setEndTimeUnixNano(endNanos))))
                .build()
                .toByteArray();
    }
}
