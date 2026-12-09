package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.Refresh;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.domain.trace.TraceSummary;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchReadSession;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchTraceReader;
import ru.aasmc.tracing.collector.opensearch.schema.IndexNames;
import ru.aasmc.tracing.collector.persistence.ImportantTraceCopy;
import ru.aasmc.tracing.collector.persistence.ImportantTraceWriter;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.persistence.TraceSummaryRepository;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.testinfra.MutableClock;
import tools.jackson.databind.node.ObjectNode;

@QueryApiIT
class QuerySnapshotIT {

    private static final Instant DAY = Instant.parse("2035-12-01T00:00:00Z");
    private static final Instant RECEIVED = DAY.plus(Duration.ofMinutes(5));
    private static final Instant NOW = DAY.plus(Duration.ofHours(2));
    private static final Instant EXPIRES = NOW.plus(Duration.ofDays(1));

    private final TraceAssembler assembler;
    private final OpenSearchClient openSearch;
    private final OpenSearchQueryExecutor queryExecutor;
    private final OpenSearchTraceReader ordinaryReader;
    private final OpenSearchOrdinaryFixture ordinary;
    private final TraceSummaryRepository summaries;
    private final SpanBatchWriter spans;
    private final ImportantTraceWriter importantWriter;
    private final MutableClock clock;

    QuerySnapshotIT(
            TraceAssembler assembler,
            OpenSearchClient openSearch,
            OpenSearchQueryExecutor queryExecutor,
            OpenSearchTraceReader ordinaryReader,
            OpenSearchOrdinaryFixture ordinary,
            TraceSummaryRepository summaries,
            SpanBatchWriter spans,
            ImportantTraceWriter importantWriter,
            MutableClock clock) {
        this.assembler = assembler;
        this.openSearch = openSearch;
        this.queryExecutor = queryExecutor;
        this.ordinaryReader = ordinaryReader;
        this.ordinary = ordinary;
        this.summaries = summaries;
        this.spans = spans;
        this.importantWriter = importantWriter;
        this.clock = clock;
    }

    @BeforeEach
    void setUp() {
        clock.setInstant(NOW);
    }

    @AfterEach
    void tearDown() {
        clock.reset();
    }

    @Test
    @DisplayName("expired cleanup удаляет children и сохраняет 404 после ordinary expiry")
    void expiredImportantIsInvisibleAfterCleanup() throws Exception {
        TraceId traceId = TestTraces.traceId();
        seedImportant(traceId, NOW.minusSeconds(1));
        ordinary.delete(traceId);

        assertThat(importantWriter.deleteExpired(NOW, 10)).isOne();
        assertThat(countImportant("important-registry", traceId)).isZero();
        assertThat(countImportant("important-span", traceId)).isZero();
        assertThatThrownBy(() -> assembler.assemble(traceId)).isInstanceOf(QueryViolationException.class);
        assertThat(summaries.summaries(List.of(traceId))).isEmpty();
    }

    @Test
    @DisplayName("DELETING скрывает ещё не удалённые children и не даёт missing summary")
    void deletingImportantChildrenAreInvisible() throws Exception {
        TraceId traceId = TestTraces.traceId();
        seedImportant(traceId, EXPIRES);
        ordinary.delete(traceId);
        markDeleting(traceId);

        assertThat(countImportant("important-span", traceId)).isOne();
        assertThatThrownBy(() -> assembler.assemble(traceId)).isInstanceOf(QueryViolationException.class);
        assertThat(summaries.summaries(List.of(traceId))).isEmpty();
    }

    @Test
    @DisplayName("удаление ordinary bucket после создания PIT отклоняется без частичного view")
    void ordinaryDropDuringReadIsRejectedWithoutPartialView() throws Exception {
        TraceId traceId = TestTraces.traceId();
        seedOrdinary(traceId);
        String index = IndexNames.bucket("tc-span-v1-", RECEIVED).name();

        try (OpenSearchReadSession session = queryExecutor.open("tc-span-read-v1")) {
            openSearch.indices().delete(delete -> delete.index(index));
            assertThatThrownBy(() -> ordinaryReader.spans(session, traceId, 10)).isInstanceOf(RuntimeException.class);
        } finally {
        }
    }

    @Test
    @DisplayName("batch summary сохраняет ordinary ID и исключает DELETING important ID")
    void batchSummaryExcludesDeletingImportant() throws Exception {
        TraceId important = TestTraces.traceId();
        TraceId ordinaryId = TestTraces.traceId();
        seedImportant(important, EXPIRES);
        seedOrdinary(ordinaryId);
        markDeleting(important);
        ordinary.delete(important);

        assertThat(summaries.summaries(List.of(important, ordinaryId)))
                .extracting(TraceSummary::traceId)
                .containsExactly(ordinaryId);
    }

    private void seedImportant(TraceId traceId, Instant expiresAt) throws IOException {
        seedOrdinary(traceId);
        importantWriter.copyImportant(
                List.of(new ImportantTraceCopy(
                        traceId.toUuid(),
                        RECEIVED,
                        RECEIVED,
                        false,
                        List.of(new ImportantTraceCopy.RuleMatch(UUID.randomUUID(), "Snapshot", expiresAt)))),
                NOW);
        refreshImportant();
    }

    private void seedOrdinary(TraceId traceId) {
        spans.write(IngestBatchBuilder.aBatch()
                .receivedAt(RECEIVED)
                .span(
                        aSpan().traceId(traceId)
                                .spanId(TestTraces.spanId().toHex())
                                .start(DAY.plus(Duration.ofMinutes(1)))
                                .build(),
                        "snapshot-resource")
                .build());
    }

    private void markDeleting(TraceId traceId) throws IOException {
        openSearch.update(
                update -> update.index("tc-important-registry-v1")
                        .id(traceId.toHex())
                        .routing(traceId.toHex())
                        .doc(Map.of("state", "DELETING", "deleting_since", NOW.toString(), "deletion_fencing_token", 1))
                        .refresh(Refresh.True),
                ObjectNode.class);
    }

    private long countImportant(String family, TraceId traceId) throws IOException {
        var response = openSearch.search(
                search -> search.index("tc-" + family + "-v1")
                        .size(0)
                        .trackTotalHits(total -> total.enabled(true))
                        .query(query ->
                                query.term(term -> term.field("trace_id").value(FieldValue.of(traceId.toHex())))),
                ObjectNode.class);
        return response.hits().total().value();
    }

    private void refreshImportant() throws IOException {
        openSearch.indices().refresh(refresh -> refresh.index("tc-important-*-v1"));
    }
}
