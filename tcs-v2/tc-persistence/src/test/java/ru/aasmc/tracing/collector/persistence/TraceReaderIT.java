package ru.aasmc.tracing.collector.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder.aBatch;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import ru.aasmc.tracing.collector.domain.trace.ResourceHash;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.testinfra.JdbcProbe;
import ru.aasmc.tracing.testinfra.TestRoles;

@PersistenceIT
class TraceReaderIT {

    private static final Duration WIDTH = Duration.ofMinutes(10);
    private static final Instant DAY = Instant.parse("2033-01-01T00:00:00Z");

    private final JdbcProbe probe = JdbcProbe.superuser();

    private final TraceReader reader;
    private final SpanBatchWriter writer;
    private final PartitionRepository partitions;

    @Autowired
    TraceReaderIT(TraceReader reader, SpanBatchWriter writer, PartitionRepository partitions) {
        this.reader = reader;
        this.writer = writer;
        this.partitions = partitions;
    }

    @BeforeEach
    void queryRole() {
        TestRoles.asQuery();
    }

    @AfterEach
    void clearRole() {
        TestRoles.clear();
    }

    @Test
    @DisplayName("трейс из двух партиций читается в порядке начала, с лимитом и своими ресурсами")
    void given_traceAcrossPartitions_when_read_then_orderedLimitedWithResources() {
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(1)), WIDTH);
        TraceId traceId = DomainIds.traceId("cc110000000000000000000000000001");
        String schemaUrl = "https://opentelemetry.io/schemas/1.24.0";
        Span later = aSpan().traceId(traceId)
                .spanId("cc11000000000002")
                .name("late-but-first")
                .start(DAY.plusSeconds(60))
                .build();
        Span earlier = aSpan().traceId(traceId)
                .spanId("cc11000000000001")
                .name("early-but-second")
                .start(DAY.plusSeconds(30))
                .build();
        writer.write(aBatch().receivedAt(DAY.plus(Duration.ofMinutes(5)))
                .resource("reader-a", "{\"service.name\":\"reader-a\",\"host\":\"h1\"}", schemaUrl)
                .span(later, "reader-a")
                .build());
        writer.write(aBatch().receivedAt(DAY.plus(Duration.ofMinutes(15)))
                .span(earlier, "reader-a")
                .build());
        TestRoles.asQuery();

        List<SpanRow> spans = reader.spans(traceId, 10);

        assertThat(spans).extracting(SpanRow::name).containsExactly("early-but-second", "late-but-first");
        SpanRow first = spans.getFirst();
        assertThat(first.traceId()).isEqualTo(traceId.toUuid());
        assertThat(first.spanId()).isEqualTo(earlier.spanId().value());
        assertThat(first.receivedAt()).isEqualTo(DAY.plus(Duration.ofMinutes(15)));
        assertThat(first.startTime()).isEqualTo(DAY.plusSeconds(30));
        assertThat(first.attributesJson()).isEqualTo("{}");

        assertThat(reader.spans(traceId, 1)).extracting(SpanRow::name).containsExactly("early-but-second");
        assertThat(reader.spans(DomainIds.traceId("cc1100000000000000000000000000ff"), 10))
                .isEmpty();

        assertThat(reader.resources(List.of())).isEmpty();
        long knownHash = IngestBatchBuilder.resourceHashOf("reader-a", schemaUrl);
        long unknownHash = IngestBatchBuilder.resourceHashOf("reader-unknown", null);
        List<ResourceRow> resources =
                reader.resources(List.of(new ResourceHash(knownHash), new ResourceHash(unknownHash)));
        assertThat(resources).hasSize(1);
        ResourceRow resource = resources.getFirst();
        assertThat(resource.hash()).isEqualTo(knownHash);
        assertThat(resource.schemaUrl()).isEqualTo(schemaUrl);
        assertThat(resource.seenAt()).isNull();
        assertThat(probe.scalar(
                        Boolean.class,
                        "SELECT CAST(? AS jsonb) = attributes FROM tc.resource WHERE resource_hash = ?",
                        resource.attributesJson(),
                        knownHash))
                .isTrue();
    }

    @Test
    @DisplayName("идентификатор спана из двух трейсов находит оба, новые первыми, с учётом лимита")
    void given_sameSpanIdInTwoTraces_when_findBySpanId_then_newestFirstAndLimited() {
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(1)), WIDTH);
        long sharedSpanId = DomainIds.spanId("cc12000000000001").value();
        TraceId olderTrace = DomainIds.traceId("cc120000000000000000000000000001");
        TraceId newerTrace = DomainIds.traceId("cc120000000000000000000000000002");
        writer.write(aBatch().receivedAt(DAY.plus(Duration.ofMinutes(5)))
                .span(
                        aSpan().traceId(olderTrace)
                                .spanId("cc12000000000001")
                                .name("older-op")
                                .start(DAY.plusSeconds(10))
                                .build(),
                        "reader-x")
                .span(
                        aSpan().traceId(newerTrace)
                                .spanId("cc12000000000001")
                                .name("newer-op")
                                .start(DAY.plusSeconds(50))
                                .build(),
                        "reader-y")
                .build());
        TestRoles.asQuery();

        List<TraceReader.SpanMatch> matches = reader.tracesContainingSpan(DomainIds.spanId("cc12000000000001"), 10);

        assertThat(matches).hasSize(2);
        assertThat(matches.get(0).traceId()).isEqualTo(newerTrace);
        assertThat(matches.get(0).spanName()).isEqualTo("newer-op");
        assertThat(matches.get(0).serviceName()).isEqualTo("reader-y");
        assertThat(matches.get(0).start()).isEqualTo(DAY.plusSeconds(50));
        assertThat(matches.get(1).traceId()).isEqualTo(olderTrace);

        assertThat(reader.tracesContainingSpan(DomainIds.spanId("cc12000000000001"), 1))
                .extracting(TraceReader.SpanMatch::traceId)
                .containsExactly(newerTrace);
        assertThat(reader.tracesContainingSpan(DomainIds.spanId("cc120000000000ff"), 10))
                .isEmpty();
    }
}
