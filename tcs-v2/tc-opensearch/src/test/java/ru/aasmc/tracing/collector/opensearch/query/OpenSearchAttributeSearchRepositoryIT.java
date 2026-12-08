package ru.aasmc.tracing.collector.opensearch.query;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder.aBatch;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.springframework.test.context.ContextConfiguration;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.testinfra.OpenSearchTestContextInitializer;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;
import ru.aasmc.tracing.testinfra.it.OpenSearchTestApplication;

@TcIntegrationTest
@ContextConfiguration(classes = OpenSearchTestApplication.class, initializers = OpenSearchTestContextInitializer.class)
class OpenSearchAttributeSearchRepositoryIT {

    private static final Instant DAY = Instant.parse("2040-01-01T00:00:00Z");
    private static final KeyValue FIRST = new KeyValue("search.k1", "v1");

    private final OpenSearchClient client;
    private OpenSearchQueryFixture fixture;

    OpenSearchAttributeSearchRepositoryIT(OpenSearchClient client) {
        this.client = client;
    }

    @BeforeEach
    void setUp() throws Exception {
        fixture = new OpenSearchQueryFixture(client, "tc-test-os-attribute-search", 3);
    }

    @AfterEach
    void cleanUp() throws Exception {
        fixture.close();
    }

    @Test
    @DisplayName("восемь критериев, дубликаты, exact boundary и 100 страниц не дают дублей или пропусков")
    void given_eightCriteriaAndHundredMatches_when_paged_then_boundedExactIntersection() throws Exception {
        List<KeyValue> criteria = IntStream.rangeClosed(1, 8)
                .mapToObj(index -> new KeyValue("search.k" + index, "v" + index))
                .toList();
        List<TraceId> descending = IntStream.iterate(100, index -> index >= 1, index -> index - 1)
                .mapToObj(OpenSearchAttributeSearchRepositoryIT::trace)
                .toList();
        IngestBatchBuilder builder = aBatch().receivedAt(OpenSearchQueryFixture.NOW)
                .searchableKeys(criteria.stream().map(KeyValue::key).toArray(String[]::new));
        for (int index = 1; index <= 100; index++) {
            var values = attributes();
            criteria.forEach(criterion -> values.put(criterion.key(), criterion.value()));
            builder.span(
                    aSpan().traceId(trace(index))
                            .spanId("%016x".formatted(index))
                            .start(DAY.plusSeconds(index))
                            .attributes(values.build())
                            .build(),
                    "search");
        }
        fixture.write(builder.build());

        List<KeyValue> withDuplicate = new ArrayList<>(criteria);
        withDuplicate.add(criteria.getFirst());
        assertThat(fixture.search.matchingTraces(withDuplicate, DAY, DAY, DAY.plusSeconds(1_000), 100))
                .containsExactlyElementsOf(descending);
        List<KeyValue> disjoint = new ArrayList<>(criteria);
        disjoint.add(new KeyValue("search.k1", "absent"));
        assertThat(fixture.search.matchingTraces(disjoint, DAY, DAY, DAY.plusSeconds(1_000), 100))
                .isEmpty();

        List<TraceId> seen = new ArrayList<>();
        TraceId cursor = null;
        for (int page = 0; page < 100; page++) {
            List<TraceId> matches = cursor == null
                    ? fixture.search.matchingTraces(List.of(FIRST), DAY, DAY, DAY.plusSeconds(1_000), 1)
                    : fixture.search.matchingTraces(List.of(FIRST), DAY, DAY, DAY.plusSeconds(1_000), cursor, 1);
            assertThat(matches).hasSize(1);
            seen.add(matches.getFirst());
            cursor = matches.getFirst();
        }
        assertThat(seen).containsExactlyElementsOf(descending).doesNotHaveDuplicates();
        assertThat(fixture.search.matchingTraces(List.of(FIRST), DAY, DAY, DAY.plusSeconds(1_000), cursor, 1))
                .isEmpty();
        assertThat(fixture.activePits()).isZero();
    }

    @Test
    @DisplayName("late spans между API-страницами не двигают живой trace ID keyset")
    void given_lateSpans_when_paging_then_everyTraceAppearsExactlyOnce() throws Exception {
        for (int index = 1; index <= 3; index++) {
            fixture.write(aBatch().receivedAt(OpenSearchQueryFixture.NOW.plusSeconds(index))
                    .searchableKeys(FIRST.key())
                    .span(span(index, FIRST), "search")
                    .build());
        }
        List<TraceId> first = fixture.search.matchingTraces(List.of(FIRST), DAY, DAY, DAY.plusSeconds(1_000), 1);
        assertThat(first).containsExactly(trace(3));

        fixture.write(aBatch().receivedAt(OpenSearchQueryFixture.NOW.plusSeconds(10))
                .searchableKeys(FIRST.key())
                .span(
                        aSpan().traceId(trace(3))
                                .spanId("0000000000000310")
                                .start(DAY.plusSeconds(3))
                                .attributes(attributes()
                                        .put(FIRST.key(), FIRST.value())
                                        .build())
                                .build(),
                        "search")
                .span(
                        aSpan().traceId(trace(1))
                                .spanId("0000000000000110")
                                .start(DAY.plusSeconds(1))
                                .attributes(attributes()
                                        .put(FIRST.key(), FIRST.value())
                                        .build())
                                .build(),
                        "search")
                .build());

        List<TraceId> second =
                fixture.search.matchingTraces(List.of(FIRST), DAY, DAY, DAY.plusSeconds(1_000), first.getLast(), 1);
        List<TraceId> third =
                fixture.search.matchingTraces(List.of(FIRST), DAY, DAY, DAY.plusSeconds(1_000), second.getLast(), 1);
        assertThat(second).containsExactly(trace(2));
        assertThat(third).containsExactly(trace(1));
    }

    private static ru.aasmc.tracing.collector.domain.trace.Span span(int index, KeyValue criterion) {
        return aSpan().traceId(trace(index))
                .spanId("%016x".formatted(index))
                .start(DAY.plusSeconds(index))
                .attributes(attributes().put(criterion.key(), criterion.value()).build())
                .build();
    }

    private static TraceId trace(int index) {
        return TraceId.parse("%032x".formatted(index));
    }
}
