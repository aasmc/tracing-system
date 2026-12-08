package ru.aasmc.tracing.collector.opensearch.query;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder.aBatch;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.query_dsl.Query;
import org.springframework.test.context.ContextConfiguration;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.testinfra.OpenSearchTestContextInitializer;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;
import ru.aasmc.tracing.testinfra.it.OpenSearchTestApplication;

@TcIntegrationTest
@ContextConfiguration(classes = OpenSearchTestApplication.class, initializers = OpenSearchTestContextInitializer.class)
class IntersectingTraceIdStreamIT {

    private static final KeyValue FIRST = new KeyValue("merge.first", "one");
    private static final KeyValue SECOND = new KeyValue("merge.second", "two");
    private static final Instant DAY = Instant.parse("2040-01-01T00:00:00Z");

    private final OpenSearchClient client;
    private OpenSearchQueryFixture fixture;

    IntersectingTraceIdStreamIT(OpenSearchClient client) {
        this.client = client;
    }

    @BeforeEach
    void setUp() throws Exception {
        fixture = new OpenSearchQueryFixture(client, "tc-test-os-intersection", 2);
        fixture.write(aBatch().receivedAt(OpenSearchQueryFixture.NOW)
                .searchableKeys(FIRST.key(), SECOND.key())
                .span(span("01", FIRST, SECOND), "merge")
                .span(span("02", FIRST), "merge")
                .span(span("03", SECOND), "merge")
                .span(span("04", FIRST, SECOND), "merge")
                .build());
    }

    @AfterEach
    void cleanUp() throws Exception {
        fixture.close();
    }

    @Test
    @DisplayName("k-way merge отбрасывает disjoint heads и завершается при исчерпании любого потока")
    void given_disjointStreams_when_intersected_then_onlyCommonIdsInDescendingOrder() throws Exception {
        try (OpenSearchReadSession session = fixture.executor.open("tc-test-os-intersection-attribute-read-v1")) {
            List<TraceIdCursorStream> streams = List.of(
                    new TraceIdCursorStream(session, filter(FIRST), null, 2),
                    new TraceIdCursorStream(session, filter(SECOND), null, 2));
            List<TraceId> matches = new IntersectingTraceIdStream(streams).nextPage(10);

            assertThat(matches)
                    .containsExactly(TraceId.parse("%032x".formatted(4)), TraceId.parse("%032x".formatted(1)))
                    .doesNotHaveDuplicates();
            assertThat(fixture.activePits()).isOne();
        }
        assertThat(fixture.activePits()).isZero();
    }

    private static Query filter(KeyValue criterion) {
        return OpenSearchQueries.and(
                OpenSearchQueries.term("key", criterion.key()),
                OpenSearchQueries.term("value", criterion.value()),
                OpenSearchQueries.receivedAtLeast(DAY),
                OpenSearchQueries.range("start_time", DAY, DAY.plusSeconds(3_600)));
    }

    private static ru.aasmc.tracing.collector.domain.trace.Span span(String suffix, KeyValue... criteria) {
        var builder = attributes();
        for (KeyValue criterion : criteria) {
            builder.put(criterion.key(), criterion.value());
        }
        return aSpan().traceId(TraceId.parse("%032x".formatted(Integer.parseInt(suffix))))
                .spanId("00000000000000" + suffix)
                .start(DAY.plusSeconds(30))
                .attributes(builder.build())
                .build();
    }
}
