package ru.aasmc.tracing.collector.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder.aBatch;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue;
import ru.aasmc.tracing.collector.domain.trace.DroppedCounts;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.domain.trace.SpanEvent;
import ru.aasmc.tracing.collector.domain.trace.SpanKind;
import ru.aasmc.tracing.collector.domain.trace.SpanLink;
import ru.aasmc.tracing.collector.domain.trace.SpanStatus;
import ru.aasmc.tracing.collector.domain.trace.StatusCode;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.collector.testmodel.domain.TestTime;
import ru.aasmc.tracing.testinfra.JdbcProbe;
import ru.aasmc.tracing.testinfra.TestRoles;

@PersistenceIT
class SpanBatchWriterIT {

    private static final Duration WIDTH = Duration.ofMinutes(10);

    private final JdbcProbe probe = JdbcProbe.superuser();

    private final SpanBatchWriter writer;
    private final PartitionRepository partitions;

    SpanBatchWriterIT(SpanBatchWriter writer, PartitionRepository partitions) {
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
    @DisplayName("записанный пакет сохраняет ресурсы, спаны и строки атрибутов со всеми значениями без потерь")
    void given_batchWithEveryValueKind_when_write_then_rowsRoundTrip() {
        Instant received = Instant.parse("2032-01-01T00:05:00Z");
        new TestPartitions(partitions).ensure(received.minus(WIDTH), received.plus(Duration.ofHours(1)), WIDTH);
        TraceId traceId = DomainIds.traceId("cc070000000000000000000000000001");
        Instant rootStart = Instant.parse("2032-01-01T00:00:00.100Z");
        Span root = aSpan().traceId(traceId)
                .spanId("cc07000000000001")
                .name("POST /login")
                .start(rootStart)
                .duration(Duration.ofMillis(30))
                .build();
        Span child = aSpan().traceId(traceId)
                .spanId("cc07000000000002")
                .parent(root.spanId())
                .name("SELECT users")
                .kind(SpanKind.CLIENT)
                .start(rootStart.plusMillis(2))
                .duration(Duration.ofMillis(3))
                .status(new SpanStatus(StatusCode.ERROR, "boom"))
                .traceState("congo=t61rcWkgMzE")
                .attributes(attributes()
                        .put("db.statement", "SELECT 1")
                        .put("db.rows", 42L)
                        .put("cache.hit", new AttributeValue.BoolValue(true))
                        .put(
                                "tags",
                                new AttributeValue.ArrayValue(
                                        List.of(new AttributeValue.StringValue("a"), new AttributeValue.IntValue(7))))
                        .put(
                                "meta",
                                new AttributeValue.KeyValueListValue(
                                        attributes().put("inner", "x").build()))
                        .put("blob", new AttributeValue.BytesValue(new byte[] {1, 2, 3}))
                        .build())
                .events(List.of(new SpanEvent(
                        "exception",
                        TestTime.at(rootStart.plusMillis(3)),
                        attributes().put("exception.type", "NPE").build(),
                        2)))
                .links(List.of(new SpanLink(
                        DomainIds.traceId("cc070000000000000000000000000099"),
                        DomainIds.spanId("cc07000000000099"),
                        "vendor=1",
                        attributes().put("link.kind", "follows").build(),
                        1)))
                .dropped(new DroppedCounts(1, 2, 3))
                .build();
        String schemaUrl = "https://opentelemetry.io/schemas/1.24.0";
        IngestBatch batch = aBatch().receivedAt(received)
                .searchableKeys("db.statement", "db.rows")
                .resource("writer-db", "{\"service.name\":\"writer-db\",\"db.system\":\"postgresql\"}", schemaUrl)
                .span(root, "writer-web")
                .span(child, "writer-db")
                .build();

        writer.write(batch);

        assertThat(probe.spanCount(traceId.toUuid())).isEqualTo(2);
        long childId = child.spanId().value();
        assertThat(probe.scalar(
                        String.class,
                        "SELECT replace(trace_id::text, '-', '') FROM tc.span WHERE span_id = :spanId",
                        Map.of("spanId", childId)))
                .isEqualTo(traceId.toHex());
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT duration_ns FROM tc.span WHERE span_id = :spanId",
                        Map.of("spanId", childId)))
                .isEqualTo(3_000_000L);
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT parent_span_id FROM tc.span WHERE span_id = :spanId",
                        Map.of("spanId", childId)))
                .isEqualTo(root.spanId().value());
        assertThat(probe.scalar(
                        Integer.class,
                        "SELECT kind::int FROM tc.span WHERE span_id = :spanId",
                        Map.of("spanId", childId)))
                .isEqualTo(3);
        assertThat(probe.scalar(
                        Integer.class,
                        "SELECT status_code::int FROM tc.span WHERE span_id = :spanId",
                        Map.of("spanId", childId)))
                .isEqualTo(2);
        assertThat(probe.scalar(
                        String.class,
                        "SELECT status_message FROM tc.span WHERE span_id = :spanId",
                        Map.of("spanId", childId)))
                .isEqualTo("boom");
        assertThat(probe.scalar(
                        String.class,
                        "SELECT trace_state FROM tc.span WHERE span_id = :spanId",
                        Map.of("spanId", childId)))
                .isEqualTo("congo=t61rcWkgMzE");
        assertThat(probe.scalar(
                        String.class,
                        "SELECT service_name FROM tc.span WHERE span_id = :spanId",
                        Map.of("spanId", childId)))
                .isEqualTo("writer-db");
        assertThat(probe.instant("SELECT start_time FROM tc.span WHERE span_id = :spanId", Map.of("spanId", childId)))
                .isEqualTo(rootStart.plusMillis(2));
        assertThat(probe.instant("SELECT received_at FROM tc.span WHERE span_id = :spanId", Map.of("spanId", childId)))
                .isEqualTo(received);
        assertThat(probe.scalar(
                        Boolean.class,
                        "SELECT attributes = CAST(:expected AS jsonb) FROM tc.span WHERE span_id = :spanId",
                        Map.of("expected", OtlpJson.attributes(child.attributes()), "spanId", childId)))
                .isTrue();
        assertThat(probe.scalar(
                        Boolean.class,
                        "SELECT events = CAST(:expected AS jsonb) FROM tc.span WHERE span_id = :spanId",
                        Map.of("expected", OtlpJson.events(child.events()), "spanId", childId)))
                .isTrue();
        assertThat(probe.scalar(
                        Boolean.class,
                        "SELECT links = CAST(:expected AS jsonb) FROM tc.span WHERE span_id = :spanId",
                        Map.of("expected", OtlpJson.links(child.links()), "spanId", childId)))
                .isTrue();
        assertThat(probe.scalar(
                        Boolean.class,
                        "SELECT dropped_counts = CAST(:expected AS jsonb) FROM tc.span WHERE span_id = :spanId",
                        Map.of("expected", OtlpJson.droppedCounts(child.dropped()), "spanId", childId)))
                .isTrue();
        assertThat(probe.scalar(
                        Boolean.class,
                        "SELECT attributes -> 'cache.hit' = 'true'::jsonb"
                                + " AND attributes -> 'tags' = '[\"a\", 7]'::jsonb"
                                + " AND attributes -> 'meta' = '{\"$kvlist\": {\"inner\": \"x\"}}'::jsonb"
                                + " AND attributes -> 'blob' = '{\"$bytes\": \"AQID\"}'::jsonb"
                                + " FROM tc.span WHERE span_id = :spanId",
                        Map.of("spanId", childId)))
                .as("bool, array, kvlist and bytes values keep their JSON forms")
                .isTrue();

        long dbHash = IngestBatchBuilder.resourceHashOf("writer-db", schemaUrl);
        assertThat(probe.scalar(
                        String.class,
                        "SELECT schema_url FROM tc.resource WHERE resource_hash = :hash",
                        Map.of("hash", dbHash)))
                .isEqualTo(schemaUrl);
        assertThat(probe.scalar(
                        Boolean.class,
                        "SELECT attributes = CAST(:expected AS jsonb) FROM tc.resource WHERE resource_hash = :hash",
                        Map.of(
                                "expected",
                                "{\"service.name\":\"writer-db\",\"db.system\":\"postgresql\"}",
                                "hash",
                                dbHash)))
                .isTrue();
        assertThat(probe.instant(
                        "SELECT last_seen_at FROM tc.resource WHERE resource_hash = :hash", Map.of("hash", dbHash)))
                .isEqualTo(received);

        assertThat(probe.attributeRows(traceId.toUuid()))
                .extracting(row -> row.get("key") + "=" + row.get("value"))
                .containsExactlyInAnyOrder("db.rows=42", "db.statement=SELECT 1");
    }

    @Test
    @DisplayName(
            "повторная запись того же пакета ничего не вставляет, а более старый пакет не двигает last_seen_at назад")
    void given_batchAlreadyWritten_when_replayAndOlderBatch_then_noDuplicatesAndMonotonicLastSeen() {
        Instant earlier = Instant.parse("2032-02-01T00:00:00Z");
        Instant later = Instant.parse("2032-02-01T01:00:00Z");
        new TestPartitions(partitions).ensure(earlier.minus(WIDTH), later.plus(Duration.ofHours(1)), WIDTH);
        TraceId traceId = DomainIds.traceId("cc080000000000000000000000000001");
        Span oldSpan = aSpan().traceId(traceId)
                .spanId("cc08000000000001")
                .start(Instant.parse("2032-01-31T23:59:00Z"))
                .attributes(attributes().put("replay.key", "v").build())
                .build();
        Span newSpan = aSpan().traceId(traceId)
                .spanId("cc08000000000002")
                .start(Instant.parse("2032-02-01T00:59:00Z"))
                .attributes(attributes().put("replay.key", "v").build())
                .build();
        IngestBatch earlierBatch = aBatch().receivedAt(earlier)
                .searchableKeys("replay.key")
                .span(oldSpan, "writer-replay")
                .build();
        IngestBatch laterBatch = aBatch().receivedAt(later)
                .searchableKeys("replay.key")
                .span(newSpan, "writer-replay")
                .build();

        writer.write(laterBatch);
        writer.write(laterBatch);
        writer.write(earlierBatch);

        assertThat(probe.spanCount(traceId.toUuid())).isEqualTo(2);
        assertThat(probe.attributeRows(traceId.toUuid())).hasSize(2);
        long hash = IngestBatchBuilder.resourceHashOf("writer-replay", null);
        assertThat(probe.scalar(
                        Long.class,
                        "SELECT count(*) FROM tc.resource WHERE resource_hash = :hash",
                        Map.of("hash", hash)))
                .isEqualTo(1);
        assertThat(probe.instant(
                        "SELECT last_seen_at FROM tc.resource WHERE resource_hash = :hash", Map.of("hash", hash)))
                .isEqualTo(later);

        writer.write(new IngestBatch(List.of(), List.of(), List.of()));
        assertThat(probe.spanCount(traceId.toUuid())).isEqualTo(2);
    }

    @Test
    @DisplayName("строка без партиции для её времени приёма падает с 23514 и ничего не записывает")
    void given_noPartitionForTheBatch_when_write_then_dataIntegrityViolation() {
        Instant received = Instant.parse("2040-06-01T00:00:00Z");
        TraceId traceId = DomainIds.traceId("cc090000000000000000000000000001");
        Span span = aSpan().traceId(traceId)
                .spanId("cc09000000000001")
                .start(received.minusSeconds(30))
                .build();
        IngestBatch batch =
                aBatch().receivedAt(received).span(span, "writer-no-partition").build();

        assertThatThrownBy(() -> writer.write(batch))
                .isInstanceOf(DataIntegrityViolationException.class)
                .rootCause()
                .isInstanceOf(SQLException.class)
                .satisfies(cause ->
                        assertThat(((SQLException) cause).getSQLState()).isEqualTo("23514"));

        assertThat(probe.spanCount(traceId.toUuid())).isZero();
        long hash = IngestBatchBuilder.resourceHashOf("writer-no-partition", null);
        assertThat(probe.resource(hash)).isNull();
    }

    @Test
    @DisplayName("сессии работают в UTC, и микросекундные метки выживают при любой зоне JVM по умолчанию")
    void given_nonUtcJvmDefault_when_writeAndRead_then_sessionUtcAndTimestampsExact() {
        TimeZone previous = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Kiritimati"));
        try {
            assertThat(probe.scalar(String.class, "SHOW TimeZone")).isEqualTo("UTC");

            Instant received = Instant.parse("2032-05-01T00:00:00.123456Z");
            Instant start = Instant.parse("2032-04-30T23:59:59.654321Z");
            new TestPartitions(partitions).ensure(received.minus(WIDTH), received.plus(WIDTH), WIDTH);
            TraceId traceId = DomainIds.traceId("cc100000000000000000000000000001");
            Span span = aSpan().traceId(traceId)
                    .spanId("cc10000000000001")
                    .start(start)
                    .duration(Duration.ofNanos(1500))
                    .build();
            writer.write(aBatch().receivedAt(received).span(span, "writer-utc").build());

            UUID uuid = traceId.toUuid();
            assertThat(probe.instant(
                            "SELECT received_at FROM tc.span WHERE trace_id = :traceId", Map.of("traceId", uuid)))
                    .isEqualTo(received);
            assertThat(probe.instant(
                            "SELECT start_time FROM tc.span WHERE trace_id = :traceId", Map.of("traceId", uuid)))
                    .isEqualTo(start);
            assertThat(probe.scalar(
                            Long.class,
                            "SELECT duration_ns FROM tc.span WHERE trace_id = :traceId",
                            Map.of("traceId", uuid)))
                    .isEqualTo(1500L);
        } finally {
            TimeZone.setDefault(previous);
        }
    }
}
