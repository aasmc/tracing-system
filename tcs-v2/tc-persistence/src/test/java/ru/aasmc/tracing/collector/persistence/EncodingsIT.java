package ru.aasmc.tracing.collector.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder.aBatch;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.domain.trace.SpanLink;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.testinfra.JdbcProbe;
import ru.aasmc.tracing.testinfra.TestRoles;

/**
 * Кодировки хранения идентификаторов и значений атрибутов.
 *
 * <p>Здесь закреплены два решения о кодировке: ссылка спана хранится без члена {@code "flags"} (у ссылки домена
 * флагов нет), а значение атрибута OTLP без установленного поля хранится как JSON {@code null}.
 */
@PersistenceIT
class EncodingsIT {

    private static final Duration WIDTH = Duration.ofMinutes(10);
    private static final Instant DAY = Instant.parse("2038-01-01T00:00:00Z");
    private static final TraceId TRACE_ID = DomainIds.traceId("ff000000000000000000000000000001");
    private static final long SPAN_ID = DomainIds.spanId("f0000000000000aa").value();

    private final JdbcProbe probe = JdbcProbe.superuser();

    private final SpanBatchWriter writer;
    private final PartitionRepository partitions;

    EncodingsIT(SpanBatchWriter writer, PartitionRepository partitions) {
        this.writer = writer;
        this.partitions = partitions;
    }

    @BeforeEach
    void ingesterRole() {
        TestRoles.asIngester();
    }

    @AfterEach
    void clearRole() {
        TestRoles.clear();
    }

    @Test
    @DisplayName(
            "идентификатор трейса со старшим битом проходит через uuid, идентификатор спана — через отрицательный bigint")
    void given_highBitIds_when_written_then_uuidAndSignedBigintRoundTrip() {
        write();

        assertThat(probe.scalar(
                        String.class,
                        "SELECT replace(trace_id::text, '-', '') FROM tc.span WHERE span_id = :spanId",
                        Map.of("spanId", SPAN_ID)))
                .isEqualTo(TRACE_ID.toHex());
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT span_id FROM tc.span WHERE trace_id = :traceId",
                        Map.of("traceId", TRACE_ID.toUuid())))
                .isEqualTo(SPAN_ID)
                .isNegative();
        assertThat(probe.scalar(
                        String.class,
                        "SELECT to_hex(span_id) FROM tc.span WHERE trace_id = :traceId",
                        Map.of("traceId", TRACE_ID.toUuid())))
                .isEqualTo("f0000000000000aa");
    }

    @Test
    @DisplayName("целые и double значения атрибутов сохраняют разные JSON-формы, крайние int64 остаются точными")
    void given_numberAttributes_when_written_then_jsonNumberFormsSurvive() {
        write();
        UUID traceUuid = TRACE_ID.toUuid();

        assertThat(jsonText("intThree", traceUuid)).isEqualTo("3");
        assertThat(jsonText("doubleThree", traceUuid)).isEqualTo("3.0");
        assertThat(jsonText("intMin", traceUuid)).isEqualTo("-9223372036854775808");
        assertThat(jsonText("intMax", traceUuid)).isEqualTo("9223372036854775807");
        String tiny = jsonText("tiny", traceUuid);
        assertThat(new BigDecimal(tiny)).isEqualByComparingTo(new BigDecimal("1.0E-5"));
        assertThat(tiny).contains(".");
        assertThat(probe.scalar(
                        Boolean.class,
                        "SELECT attributes -> 'notANumber' = '\"NaN\"'::jsonb"
                                + " AND attributes -> 'posInf' = '\"Infinity\"'::jsonb FROM tc.span WHERE trace_id = :traceId",
                        Map.of("traceId", traceUuid)))
                .isTrue();
    }

    @Test
    @DisplayName("пустое значение атрибута хранится как JSON null, у ссылки без флагов нет члена flags")
    void given_emptyValueAndLink_when_written_then_settledJsonForms() {
        write();
        UUID traceUuid = TRACE_ID.toUuid();

        assertThat(probe.scalar(
                        Boolean.class,
                        "SELECT jsonb_exists(attributes, 'empty') AND attributes -> 'empty' = 'null'::jsonb"
                                + " FROM tc.span WHERE trace_id = :traceId",
                        Map.of("traceId", traceUuid)))
                .isTrue();
        assertThat(probe.scalar(
                        String.class,
                        "SELECT links -> 0 ->> 'traceId' FROM tc.span WHERE trace_id = :traceId",
                        Map.of("traceId", traceUuid)))
                .isEqualTo("cc180000000000000000000000000001");
        assertThat(probe.scalar(
                        String.class,
                        "SELECT links -> 0 ->> 'traceState' FROM tc.span WHERE trace_id = :traceId",
                        Map.of("traceId", traceUuid)))
                .isEqualTo("vendor=9");
        assertThat(probe.scalar(
                        Boolean.class,
                        "SELECT NOT jsonb_exists(links -> 0, 'flags') FROM tc.span WHERE trace_id = :traceId",
                        Map.of("traceId", traceUuid)))
                .isTrue();
    }

    private String jsonText(String key, UUID traceUuid) {
        return probe.scalar(
                String.class,
                "SELECT attributes ->> :key FROM tc.span WHERE trace_id = :traceId",
                Map.of("key", key, "traceId", traceUuid));
    }

    private void write() {
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(1)), WIDTH);
        AttributesBuilder attributeValues = attributes()
                .put("intThree", new AttributeValue.IntValue(3))
                .put("doubleThree", new AttributeValue.DoubleValue(3.0))
                .put("intMin", new AttributeValue.IntValue(Long.MIN_VALUE))
                .put("intMax", new AttributeValue.IntValue(Long.MAX_VALUE))
                .put("tiny", new AttributeValue.DoubleValue(1.0E-5))
                .put("notANumber", new AttributeValue.DoubleValue(Double.NaN))
                .put("posInf", new AttributeValue.DoubleValue(Double.POSITIVE_INFINITY))
                .put("empty", new AttributeValue.EmptyValue());
        Span span = aSpan().traceId(TRACE_ID)
                .spanId("f0000000000000aa")
                .name("encodings")
                .start(DAY.plusSeconds(30))
                .attributes(attributeValues.build())
                .links(List.of(new SpanLink(
                        DomainIds.traceId("cc180000000000000000000000000001"),
                        DomainIds.spanId("cc18000000000001"),
                        "vendor=9",
                        attributes().put("link.kind", "follows").build(),
                        0)))
                .build();
        writer.write(aBatch().receivedAt(DAY.plus(Duration.ofMinutes(10)))
                .span(span, "encodings-svc")
                .build());
    }
}
