package ru.aasmc.tracing.collector.opensearch.query;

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
import org.opensearch.client.opensearch.OpenSearchClient;
import org.springframework.test.context.ContextConfiguration;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.domain.trace.SpanKind;
import ru.aasmc.tracing.collector.domain.trace.SpanWithService;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.domain.trace.TraceSummary;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.testinfra.OpenSearchTestContextInitializer;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;
import ru.aasmc.tracing.testinfra.it.OpenSearchTestApplication;

@TcIntegrationTest
@ContextConfiguration(classes = OpenSearchTestApplication.class, initializers = OpenSearchTestContextInitializer.class)
class OpenSearchTraceSummaryRepositoryIT {

    private static final Instant DAY = Instant.parse("2040-01-01T00:00:00Z");

    private final OpenSearchClient client;
    private OpenSearchQueryFixture fixture;

    OpenSearchTraceSummaryRepositoryIT(OpenSearchClient client) {
        this.client = client;
    }

    @BeforeEach
    void setUp() throws Exception {
        fixture = new OpenSearchQueryFixture(client, "tc-test-os-summaries", 3);
    }

    @AfterEach
    void cleanUp() throws Exception {
        fixture.close();
    }

    @Test
    @DisplayName("точные count/error/time/services/root совпадают с доменной сводкой полного и частичного трейса")
    void given_fullAndPartialTraces_when_summaries_then_equalDomainSummaries() throws Exception {
        TraceId full = DomainIds.traceId("cc150000000000000000000000000001");
        TraceId partial = DomainIds.traceId("cc150000000000000000000000000002");
        Instant rootStart = DAY.plusSeconds(60);
        Span root = aSpan().traceId(full)
                .spanId("cc15000000000001")
                .name("GET /order")
                .start(rootStart)
                .duration(Duration.ofMillis(10))
                .build();
        Span failing = aSpan().traceId(full)
                .spanId("cc15000000000002")
                .parent(root.spanId())
                .name("charge")
                .kind(SpanKind.CLIENT)
                .start(rootStart.plusMillis(5))
                .duration(Duration.ofMillis(2))
                .error()
                .build();
        Span other = aSpan().traceId(full)
                .spanId("cc15000000000003")
                .parent(root.spanId())
                .name("reserve")
                .start(rootStart.plusMillis(2))
                .duration(Duration.ofMillis(20))
                .build();
        Span orphan = aSpan().traceId(partial)
                .spanId("cc15000000000004")
                .parent(DomainIds.spanId("cc15000000000099"))
                .name("late-fragment")
                .start(DAY.plusSeconds(120))
                .duration(Duration.ofMillis(5))
                .build();
        fixture.write(aBatch().receivedAt(DAY.plus(Duration.ofMinutes(10)))
                .span(root, "sum-a")
                .span(failing, "sum-a")
                .span(other, "sum-b")
                .span(orphan, "sum-c")
                .build());

        List<TraceSummary> result = fixture.summaries.summaries(
                List.of(full, partial, DomainIds.traceId("cc1500000000000000000000000000ff")));
        Map<TraceId, TraceSummary> byTrace =
                result.stream().collect(Collectors.toMap(TraceSummary::traceId, Function.identity()));
        assertThat(result).hasSize(2);
        assertThat(byTrace.get(full))
                .isEqualTo(TraceSummary.of(List.of(
                        new SpanWithService("sum-a", root),
                        new SpanWithService("sum-a", failing),
                        new SpanWithService("sum-b", other))));
        assertThat(byTrace.get(partial)).isEqualTo(TraceSummary.of(List.of(new SpanWithService("sum-c", orphan))));
        assertThat(byTrace.get(partial).rootSpanFound()).isFalse();
        assertThat(fixture.summaries.summaries(List.of())).isEmpty();
    }

    @Test
    @DisplayName("при равном start корень выбирается по unsigned span ID")
    void given_parentlessSpansTiedOnStart_when_summaries_then_unsignedSpanIdTieBreak() throws Exception {
        TraceId traceId = DomainIds.traceId("cc150000000000000000000000000003");
        Instant start = DAY.plusSeconds(60);
        Span low = aSpan().traceId(traceId)
                .spanId("0000000000000001")
                .name("low-id-root")
                .start(start)
                .duration(Duration.ofMillis(4))
                .build();
        Span high = aSpan().traceId(traceId)
                .spanId("8000000000000000")
                .name("high-id-root")
                .start(start)
                .duration(Duration.ofMillis(4))
                .build();
        fixture.write(aBatch().receivedAt(DAY.plus(Duration.ofMinutes(10)))
                .span(low, "sum-tie")
                .span(high, "sum-tie")
                .build());

        assertThat(fixture.summaries.summaries(List.of(traceId)))
                .containsExactly(TraceSummary.of(
                        List.of(new SpanWithService("sum-tie", low), new SpanWithService("sum-tie", high))));
        assertThat(fixture.activePits()).isZero();
    }
}
