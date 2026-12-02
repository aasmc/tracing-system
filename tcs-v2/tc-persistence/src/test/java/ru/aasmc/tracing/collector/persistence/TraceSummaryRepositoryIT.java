package ru.aasmc.tracing.collector.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder.aBatch;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.domain.trace.SpanKind;
import ru.aasmc.tracing.collector.domain.trace.SpanWithService;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.domain.trace.TraceSummary;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.testinfra.TestRoles;

@PersistenceIT
class TraceSummaryRepositoryIT {

    private static final Duration WIDTH = Duration.ofMinutes(10);
    private static final Instant DAY = Instant.parse("2035-01-01T00:00:00Z");

    private final TraceSummaryRepository summaries;
    private final SpanBatchWriter writer;
    private final PartitionRepository partitions;

    @Autowired
    TraceSummaryRepositoryIT(TraceSummaryRepository summaries, SpanBatchWriter writer, PartitionRepository partitions) {
        this.summaries = summaries;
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
    @DisplayName("сводки, вычисленные в базе, равны доменным для тех же спанов, включая частичные трейсы")
    void given_fullAndPartialTraces_when_summaries_then_equalDomainSummaries() {
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(1)), WIDTH);
        TraceId fullTrace = DomainIds.traceId("cc150000000000000000000000000001");
        TraceId partialTrace = DomainIds.traceId("cc150000000000000000000000000002");
        TraceId unknownTrace = DomainIds.traceId("cc1500000000000000000000000000ff");
        Instant rootStart = DAY.plusSeconds(60);
        Span root = aSpan().traceId(fullTrace)
                .spanId("cc15000000000001")
                .name("GET /order")
                .start(rootStart)
                .duration(Duration.ofMillis(10))
                .build();
        Span failingChild = aSpan().traceId(fullTrace)
                .spanId("cc15000000000002")
                .parent(root.spanId())
                .name("charge")
                .kind(SpanKind.CLIENT)
                .start(rootStart.plusMillis(5))
                .duration(Duration.ofMillis(2))
                .error()
                .build();
        Span otherServiceChild = aSpan().traceId(fullTrace)
                .spanId("cc15000000000003")
                .parent(root.spanId())
                .name("reserve")
                .start(rootStart.plusMillis(2))
                .duration(Duration.ofMillis(20))
                .build();
        Span orphan = aSpan().traceId(partialTrace)
                .spanId("cc15000000000004")
                .parent(DomainIds.spanId("cc15000000000099"))
                .name("late-fragment")
                .start(DAY.plusSeconds(120))
                .duration(Duration.ofMillis(5))
                .build();
        writer.write(aBatch().receivedAt(DAY.plus(Duration.ofMinutes(10)))
                .span(root, "sum-a")
                .span(failingChild, "sum-a")
                .span(otherServiceChild, "sum-b")
                .span(orphan, "sum-c")
                .build());
        TestRoles.asQuery();

        List<TraceSummary> result = summaries.summaries(List.of(fullTrace, partialTrace, unknownTrace));

        assertThat(result).hasSize(2);
        Map<TraceId, TraceSummary> byTrace =
                result.stream().collect(Collectors.toMap(TraceSummary::traceId, Function.identity()));
        TraceSummary expectedFull = TraceSummary.of(List.of(
                new SpanWithService("sum-a", root),
                new SpanWithService("sum-a", failingChild),
                new SpanWithService("sum-b", otherServiceChild)));
        assertThat(byTrace.get(fullTrace)).isEqualTo(expectedFull);
        TraceSummary expectedPartial = TraceSummary.of(List.of(new SpanWithService("sum-c", orphan)));
        assertThat(byTrace.get(partialTrace)).isEqualTo(expectedPartial);
        assertThat(expectedPartial.rootSpanFound()).isFalse();
        assertThat(summaries.summaries(List.of())).isEmpty();
    }

    @Test
    @DisplayName("среди безродительских спанов с одним временем начала корень — с меньшим беззнаковым идентификатором")
    void given_parentlessSpansTiedOnStart_when_summaries_then_unsignedSpanIdTieBreak() {
        Instant day = Instant.parse("2035-02-01T00:00:00Z");
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(day, day.plus(Duration.ofHours(1)), WIDTH);
        TraceId traceId = DomainIds.traceId("cc150000000000000000000000000003");
        Instant start = day.plusSeconds(60);
        Span lowId = aSpan().traceId(traceId)
                .spanId("0000000000000001")
                .name("low-id-root")
                .start(start)
                .duration(Duration.ofMillis(4))
                .build();
        Span highId = aSpan().traceId(traceId)
                .spanId("8000000000000000")
                .name("high-id-root")
                .start(start)
                .duration(Duration.ofMillis(4))
                .build();
        writer.write(aBatch().receivedAt(day.plus(Duration.ofMinutes(10)))
                .span(lowId, "sum-tie")
                .span(highId, "sum-tie")
                .build());
        TestRoles.asQuery();

        List<TraceSummary> result = summaries.summaries(List.of(traceId));

        TraceSummary expected =
                TraceSummary.of(List.of(new SpanWithService("sum-tie", lowId), new SpanWithService("sum-tie", highId)));
        assertThat(result).containsExactly(expected);
        assertThat(result.getFirst().rootSpanName()).isEqualTo("low-id-root");
    }
}
