package ru.aasmc.tracing.collector.opensearch.important;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.opensearch.important.OpenSearchImportantFixture.NOW;
import static ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder.aBatch;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.Conflicts;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.Refresh;
import org.springframework.test.context.ContextConfiguration;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.ResourceHash;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.ImportantTraceCopy;
import ru.aasmc.tracing.collector.persistence.ImportantTraceFilter;
import ru.aasmc.tracing.collector.persistence.ImportantTraceStats;
import ru.aasmc.tracing.collector.persistence.ImportantTraceStatsFilter;
import ru.aasmc.tracing.collector.persistence.IngestBatch;
import ru.aasmc.tracing.testinfra.OpenSearchTestContextInitializer;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;
import ru.aasmc.tracing.testinfra.it.OpenSearchTestApplication;

@TcIntegrationTest
@ContextConfiguration(classes = OpenSearchTestApplication.class, initializers = OpenSearchTestContextInitializer.class)
class ImportantTraceReadRepositoriesIT {

    private static final TraceId FIRST = TraceId.parse("52000000000000000000000000000001");
    private static final TraceId SECOND = TraceId.parse("52000000000000000000000000000002");
    private static final TraceId THIRD = TraceId.parse("52000000000000000000000000000003");
    private static final UUID RULE_1 = UUID.fromString("52000000-0000-0000-0000-000000000001");
    private static final UUID RULE_2 = UUID.fromString("52000000-0000-0000-0000-000000000002");
    private static final List<KeyValue> AND = List.of(new KeyValue("client_id", "shared"), new KeyValue("env", "prod"));

    private final OpenSearchClient client;
    private OpenSearchImportantFixture fixture;

    ImportantTraceReadRepositoriesIT(OpenSearchClient client) {
        this.client = client;
    }

    @BeforeEach
    void setUp() throws Exception {
        fixture = new OpenSearchImportantFixture(client, "tc-test-os-important-read");
    }

    @AfterEach
    void cleanUp() throws Exception {
        fixture.close();
    }

    @Test
    @DisplayName("important reader/search сохраняют ресурс, AND, rule/errors, first/next и exact stats")
    void readersSearchAndStats() throws Exception {
        seed(FIRST, RULE_1, false, NOW.plusSeconds(1_000));
        seed(SECOND, RULE_1, true, NOW.plusSeconds(1_000));
        seed(THIRD, RULE_2, false, NOW.plusSeconds(1_000));
        ImportantTraceFilter filter = new ImportantTraceFilter(
                AND, OpenSearchImportantFixture.DAY.minusSeconds(1), NOW.plusSeconds(1), null, false);
        List<TraceId> expected =
                List.of(FIRST, SECOND, THIRD).stream().sorted().toList().reversed();

        List<TraceId> first = fixture.search.search(filter, NOW, null, 2);
        List<TraceId> next = fixture.search.search(filter, NOW, first.getLast(), 2);

        assertThat(first).containsExactlyElementsOf(expected.subList(0, 2));
        assertThat(next).containsExactly(expected.get(2));
        assertThat(fixture.search.search(
                        new ImportantTraceFilter(List.of(), filter.from(), filter.to(), RULE_1, true), NOW, null, 10))
                .containsExactly(SECOND);
        assertThat(fixture.search.stats(new ImportantTraceStatsFilter(filter.from(), filter.to(), null, false), NOW))
                .isEqualTo(new ImportantTraceStats(3, 1));
        assertThat(fixture.search.stats(new ImportantTraceStatsFilter(filter.from(), filter.to(), RULE_1, true), NOW))
                .isEqualTo(new ImportantTraceStats(1, 1));
        assertThat(fixture.reader.spans(FIRST, 10)).hasSize(1);
        assertThat(fixture.summaries.summaries(List.of(FIRST, SECOND, THIRD))).hasSize(3);
        assertThat(fixture.links.valuesOf(List.of(FIRST), List.of("client_id")))
                .singleElement()
                .satisfies(value -> assertThat(value.value()).isEqualTo("shared"));
        assertThat(fixture.reader.resources(fixture.reader.spans(FIRST, 10).stream()
                        .map(row -> new ResourceHash(row.resourceHash()))
                        .toList()))
                .singleElement()
                .satisfies(resource -> assertThat(resource.attributesJson()).contains("important-service"));
    }

    @Test
    @DisplayName("expired и DELETING скрывают registry, spans, summaries, links, search и stats")
    void expiredAndDeletingInvisible() throws Exception {
        seed(FIRST, RULE_1, false, NOW.minusSeconds(1));
        seed(SECOND, RULE_1, false, NOW.plusSeconds(1_000));
        fixture.markDeleting(SECOND, 91);
        ImportantTraceFilter filter = new ImportantTraceFilter(
                List.of(), OpenSearchImportantFixture.DAY.minusSeconds(1), NOW.plusSeconds(1), null, false);

        assertThat(fixture.metadata.findUnexpired(FIRST, NOW)).isEmpty();
        assertThat(fixture.metadata.findUnexpired(SECOND, NOW)).isEmpty();
        assertThat(fixture.reader.spans(FIRST, 10)).isEmpty();
        assertThat(fixture.reader.spans(SECOND, 10)).isEmpty();
        assertThat(fixture.summaries.summaries(List.of(FIRST, SECOND))).isEmpty();
        assertThat(fixture.links.valuesOf(List.of(FIRST, SECOND), List.of("client_id")))
                .isEmpty();
        assertThat(fixture.search.search(filter, NOW, null, 10)).isEmpty();
        assertThat(fixture.search.stats(new ImportantTraceStatsFilter(filter.from(), filter.to(), null, false), NOW))
                .isEqualTo(new ImportantTraceStats(0, 0));
    }

    @Test
    @DisplayName("частично удалённые children не видны без live registry и не возвращаются links")
    void partiallyDeletedChildren() throws Exception {
        seed(FIRST, RULE_1, false, NOW.plusSeconds(1_000));
        var response = client.deleteByQuery(delete -> delete.index(fixture.prefix + "-important-attribute-v1")
                .query(query -> query.term(term -> term.field("trace_id").value(FieldValue.of(FIRST.toHex()))))
                .conflicts(Conflicts.Abort)
                .refresh(Refresh.True));
        assertThat(response.failures()).isEmpty();
        fixture.markDeleting(FIRST, 92);

        assertThat(fixture.count("important-span", FIRST)).isOne();
        assertThat(fixture.reader.spans(FIRST, 10)).isEmpty();
        assertThat(fixture.summaries.summaries(List.of(FIRST))).isEmpty();
        assertThat(fixture.links.valuesOf(List.of(FIRST), List.of("client_id"))).isEmpty();
    }

    private void seed(TraceId traceId, UUID ruleId, boolean error, Instant expiresAt) throws Exception {
        var span = aSpan().traceId(traceId)
                .spanId("5200000000000001")
                .start(OpenSearchImportantFixture.DAY)
                .attributes(attributes()
                        .put("client_id", "shared")
                        .put("env", "prod")
                        .build());
        if (error) {
            span.error();
        }
        IngestBatch batch = aBatch().receivedAt(NOW)
                .searchableKeys("client_id", "env")
                .span(span.build(), "important-service")
                .build();
        fixture.write(batch);
        fixture.writer.copyImportant(
                List.of(new ImportantTraceCopy(
                        traceId.toUuid(),
                        NOW,
                        NOW,
                        error,
                        List.of(new ImportantTraceCopy.RuleMatch(ruleId, "snapshot", expiresAt)))),
                NOW);
        fixture.refreshImportant();
    }
}
