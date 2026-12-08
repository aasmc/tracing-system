package ru.aasmc.tracing.collector.opensearch.query;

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
import org.opensearch.client.opensearch.OpenSearchClient;
import org.springframework.test.context.ContextConfiguration;
import ru.aasmc.tracing.collector.domain.trace.ResourceHash;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.ResourceRow;
import ru.aasmc.tracing.collector.persistence.SpanRow;
import ru.aasmc.tracing.collector.persistence.TraceReader;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.testinfra.OpenSearchTestContextInitializer;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;
import ru.aasmc.tracing.testinfra.it.OpenSearchTestApplication;

@TcIntegrationTest
@ContextConfiguration(classes = OpenSearchTestApplication.class, initializers = OpenSearchTestContextInitializer.class)
class OpenSearchTraceReaderIT {

    private static final Instant DAY = Instant.parse("2040-01-01T00:00:00Z");

    private final OpenSearchClient client;
    private OpenSearchQueryFixture fixture;

    OpenSearchTraceReaderIT(OpenSearchClient client) {
        this.client = client;
    }

    @BeforeEach
    void setUp() throws Exception {
        fixture = new OpenSearchQueryFixture(client, "tc-test-os-trace-reader", 3);
    }

    @AfterEach
    void cleanUp() throws Exception {
        fixture.close();
    }

    @Test
    @DisplayName("split trace читается по start/span ID, а ресурсы — только из buckets возвращённых спанов")
    void given_traceAcrossBuckets_when_read_then_orderedSpansAndBucketLocalResources() throws Exception {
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
        fixture.write(aBatch().receivedAt(DAY.plus(Duration.ofMinutes(5)))
                .resource("reader-a", "{\"service.name\":\"reader-a\",\"host\":\"h1\"}", schemaUrl)
                .span(later, "reader-a")
                .build());
        fixture.write(aBatch().receivedAt(DAY.plus(Duration.ofMinutes(15)))
                .span(earlier, "reader-a")
                .build());

        List<SpanRow> spans = fixture.traces.spans(traceId, 10);
        assertThat(spans).extracting(SpanRow::name).containsExactly("early-but-second", "late-but-first");
        assertThat(spans.getFirst().receivedAt()).isEqualTo(DAY.plus(Duration.ofMinutes(15)));
        assertThat(fixture.traces.spans(traceId, 1)).extracting(SpanRow::name).containsExactly("early-but-second");
        assertThat(fixture.traces.spans(DomainIds.traceId("cc1100000000000000000000000000ff"), 10))
                .isEmpty();

        long knownHash = IngestBatchBuilder.resourceHashOf("reader-a", schemaUrl);
        try (OpenSearchReadSession session = fixture.executor.open(
                "tc-test-os-trace-reader-span-read-v1", "tc-test-os-trace-reader-resource-read-v1")) {
            List<ResourceRow> resources = fixture.traces.resources(
                    session,
                    List.of(new ResourceHash(knownHash)),
                    spans.stream().map(SpanRow::receivedAt).toList());
            assertThat(resources).singleElement().satisfies(resource -> {
                assertThat(resource.hash()).isEqualTo(knownHash);
                assertThat(resource.schemaUrl()).isEqualTo(schemaUrl);
                assertThat(resource.seenAt()).isNull();
                assertThat(resource.attributesJson()).contains("\"host\":\"h1\"");
            });
        }
        assertThat(fixture.traces.resources(List.of())).isEmpty();
        assertThat(fixture.activePits()).isZero();
    }

    @Test
    @DisplayName("одинаковый span ID из двух трейсов возвращает новые совпадения первыми и соблюдает limit")
    void given_sameSpanIdInTwoTraces_when_findBySpanId_then_newestFirstAndLimited() throws Exception {
        TraceId older = DomainIds.traceId("cc120000000000000000000000000001");
        TraceId newer = DomainIds.traceId("cc120000000000000000000000000002");
        fixture.write(aBatch().receivedAt(DAY.plus(Duration.ofMinutes(5)))
                .span(
                        aSpan().traceId(older)
                                .spanId("cc12000000000001")
                                .name("older-op")
                                .start(DAY.plusSeconds(10))
                                .build(),
                        "reader-x")
                .span(
                        aSpan().traceId(newer)
                                .spanId("cc12000000000001")
                                .name("newer-op")
                                .start(DAY.plusSeconds(50))
                                .build(),
                        "reader-y")
                .build());

        assertThat(fixture.traces.tracesContainingSpan(DomainIds.spanId("cc12000000000001"), 10))
                .extracting(TraceReader.SpanMatch::traceId)
                .containsExactly(newer, older);
        assertThat(fixture.traces.tracesContainingSpan(DomainIds.spanId("cc12000000000001"), 1))
                .extracting(TraceReader.SpanMatch::traceId)
                .containsExactly(newer);
        assertThat(fixture.traces.tracesContainingSpan(DomainIds.spanId("cc120000000000ff"), 10))
                .isEmpty();
    }
}
