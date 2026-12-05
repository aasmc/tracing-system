package ru.aasmc.tracing.collector.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.StatusCode;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TestRoles;

@PersistenceIT
class ImportantTraceReadRepositoriesIT {

    private static final Instant DAY = Instant.parse("2035-10-01T00:00:00Z");
    private static final Instant RECEIVED = DAY.plus(Duration.ofMinutes(5));
    private static final Instant NOW = DAY.plus(Duration.ofHours(2));
    private static final Instant EXPIRES = NOW.plus(Duration.ofDays(1));
    private static final TraceId IMPORTANT = TraceId.fromUuid(UUID.fromString("40000000-0000-0000-0000-000000000001"));
    private static final TraceId ORDINARY = TraceId.fromUuid(UUID.fromString("40000000-0000-0000-0000-000000000002"));
    private static final TraceId THIRD = TraceId.fromUuid(UUID.fromString("40000000-0000-0000-0000-000000000003"));
    private static final UUID FIRST_RULE = UUID.fromString("40000000-0000-0000-0000-000000000011");
    private static final UUID SECOND_RULE = UUID.fromString("40000000-0000-0000-0000-000000000012");
    private static final String SPAN_ID = "4000000000000001";
    private static final List<KeyValue> AND = List.of(new KeyValue("client_id", "shared"), new KeyValue("env", "prod"));

    private final SpanBatchWriter spans;
    private final ImportantTraceWriter importantWriter;
    private final TraceReader reader;
    private final TraceSummaryRepository summaries;
    private final ImportantTraceMetadataRepository metadata;
    private final ImportantTraceSearchRepository search;
    private final PartitionRepository partitions;
    private final MutableClock clock;
    private final NamedParameterJdbcTemplate jdbc;

    ImportantTraceReadRepositoriesIT(
            SpanBatchWriter spans,
            ImportantTraceWriter importantWriter,
            TraceReader reader,
            TraceSummaryRepository summaries,
            ImportantTraceMetadataRepository metadata,
            ImportantTraceSearchRepository search,
            PartitionRepository partitions,
            MutableClock clock,
            NamedParameterJdbcTemplate jdbc) {
        this.spans = spans;
        this.importantWriter = importantWriter;
        this.reader = reader;
        this.summaries = summaries;
        this.metadata = metadata;
        this.search = search;
        this.partitions = partitions;
        this.clock = clock;
        this.jdbc = jdbc;
    }

    @BeforeEach
    void setUp() {
        cleanFixtures();
        clock.setInstant(NOW);
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(3)), Duration.ofMinutes(10));
        TestRoles.asQuery();
    }

    @AfterEach
    void tearDown() {
        cleanFixtures();
        clock.reset();
    }

    @Test
    @DisplayName("первый час не дублирует спаны и сводки, а span ID и ресурс читаются с важной копией")
    void given_importantAndOrdinary_when_routed_then_deduplicatedAndMetadataRetained() {
        seedSuccessful(IMPORTANT, FIRST_RULE, EXPIRES);
        seedOrdinary(ORDINARY);
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM tc.important_trace WHERE trace_id = :id",
                        Map.of("id", IMPORTANT.toUuid()),
                        Long.class))
                .isOne();
        assertThat(jdbc.queryForObject(
                                "SELECT expires_at FROM tc.important_trace WHERE trace_id = :id",
                                Map.of("id", IMPORTANT.toUuid()),
                                java.sql.Timestamp.class)
                        .toInstant())
                .isEqualTo(EXPIRES);

        assertThat(reader.spans(IMPORTANT, 10)).hasSize(1);
        assertThat(summaries.summaries(List.of(IMPORTANT))).singleElement().satisfies(summary -> {
            assertThat(summary.spanCount()).isEqualTo(1);
            assertThat(summary.errorCount()).isZero();
        });
        assertThat(reader.tracesContainingSpan(SpanId.parse(SPAN_ID), 10))
                .extracting(TraceReader.SpanMatch::traceId)
                .containsExactlyInAnyOrder(IMPORTANT, ORDINARY);
        assertThat(reader.resources(reader.spans(IMPORTANT, 10).stream()
                        .map(row -> new ru.aasmc.tracing.collector.domain.trace.ResourceHash(row.resourceHash()))
                        .toList()))
                .singleElement()
                .satisfies(resource -> assertThat(resource.attributesJson()).contains("important-svc"));
        assertThat(metadata.findUnexpired(IMPORTANT, NOW)).hasValueSatisfying(value -> {
            assertThat(value.expiresAt()).isEqualTo(EXPIRES);
            assertThat(value.matchedRules())
                    .containsExactly(new ImportantTraceMetadata.MatchedRule(FIRST_RULE, "Deleted rule snapshot"));
        });
    }

    @Test
    @DisplayName("после удаления ordinary строк важный трейс читается, а обычный исчезает")
    void dropOrdinaryRows() {
        seedSuccessful(IMPORTANT, FIRST_RULE, EXPIRES);
        seedOrdinary(ORDINARY);
        dropOrdinary(IMPORTANT);
        dropOrdinary(ORDINARY);
        TestRoles.asQuery();

        assertThat(reader.spans(IMPORTANT, 10)).hasSize(1);
        assertThat(reader.spans(ORDINARY, 10)).isEmpty();
        assertThat(summaries.summaries(List.of(IMPORTANT, ORDINARY)))
                .extracting(summary -> summary.traceId())
                .containsExactly(IMPORTANT);
    }

    @Test
    @DisplayName("important search выполняет AND, rule/errorsOnly фильтры и стабильный keyset")
    void importantSearchAndKeyset() {
        seedSuccessful(IMPORTANT, FIRST_RULE, EXPIRES);
        seedError(ORDINARY, FIRST_RULE, EXPIRES);
        seedSuccessful(THIRD, SECOND_RULE, EXPIRES);
        TestRoles.asQuery();
        ImportantTraceFilter filter = new ImportantTraceFilter(AND, DAY, NOW.plusSeconds(1), null, false);
        List<TraceId> expected =
                List.of(IMPORTANT, ORDINARY, THIRD).stream().sorted().toList().reversed();

        List<TraceId> first = search.search(filter, NOW, null, 2);
        List<TraceId> second = search.search(filter, NOW, first.getLast(), 2);

        assertThat(first).containsExactlyElementsOf(expected.subList(0, 2));
        assertThat(second).containsExactly(expected.get(2));
        ImportantTraceFilter errors = new ImportantTraceFilter(List.of(), DAY, NOW.plusSeconds(1), FIRST_RULE, true);
        assertThat(search.search(errors, NOW, null, 10)).containsExactly(ORDINARY);
        ImportantTraceFilter secondRule =
                new ImportantTraceFilter(List.of(), DAY, NOW.plusSeconds(1), SECOND_RULE, false);
        assertThat(search.search(secondRule, NOW, null, 10)).containsExactly(THIRD);
    }

    @Test
    @DisplayName("stats считает живые трейсы, ошибки и rule/errorsOnly фильтры")
    void importantStats() {
        seedSuccessful(IMPORTANT, FIRST_RULE, EXPIRES);
        seedError(ORDINARY, FIRST_RULE, EXPIRES);
        seedSuccessful(THIRD, SECOND_RULE, EXPIRES);
        TestRoles.asQuery();

        assertThat(search.stats(new ImportantTraceStatsFilter(DAY, NOW.plusSeconds(1), null, false), NOW))
                .isEqualTo(new ImportantTraceStats(3, 1));
        assertThat(search.stats(new ImportantTraceStatsFilter(DAY, NOW.plusSeconds(1), FIRST_RULE, false), NOW))
                .isEqualTo(new ImportantTraceStats(2, 1));
        assertThat(search.stats(new ImportantTraceStatsFilter(DAY, NOW.plusSeconds(1), null, true), NOW))
                .isEqualTo(new ImportantTraceStats(1, 1));
    }

    @Test
    @DisplayName("истёкший important трейс исключается из маршрутизации, поиска и stats")
    void expiredImportantExcluded() {
        seedSuccessful(IMPORTANT, FIRST_RULE, NOW.minusSeconds(1));
        dropOrdinary(IMPORTANT);
        TestRoles.asQuery();

        assertThat(reader.spans(IMPORTANT, 10)).isEmpty();
        assertThat(reader.tracesContainingSpan(SpanId.parse(SPAN_ID), 10)).isEmpty();
        assertThat(metadata.findUnexpired(IMPORTANT, NOW)).isEmpty();
        assertThat(search.search(
                        new ImportantTraceFilter(List.of(), DAY, NOW.plusSeconds(1), null, false), NOW, null, 10))
                .isEmpty();
        assertThat(search.stats(new ImportantTraceStatsFilter(DAY, NOW.plusSeconds(1), null, false), NOW))
                .isEqualTo(new ImportantTraceStats(0, 0));
    }

    private void seedSuccessful(TraceId traceId, UUID ruleId, Instant expiresAt) {
        seedSpan(traceId, ruleId, expiresAt, importantSpan(traceId).build());
    }

    private void seedError(TraceId traceId, UUID ruleId, Instant expiresAt) {
        seedSpan(traceId, ruleId, expiresAt, importantSpan(traceId).error().build());
    }

    private void seedSpan(TraceId traceId, UUID ruleId, Instant expiresAt, Span span) {
        TestRoles.asIngester();
        String service = traceId.equals(IMPORTANT) ? "important-svc" : "important-svc-" + traceId.toHex();
        spans.write(IngestBatchBuilder.aBatch()
                .receivedAt(RECEIVED)
                .searchableKeys("client_id", "env")
                .span(span, service)
                .build());
        importantWriter.copyImportant(
                List.of(new ImportantTraceCopy(
                        traceId.toUuid(),
                        RECEIVED,
                        RECEIVED,
                        span.status().code() == StatusCode.ERROR,
                        List.of(new ImportantTraceCopy.RuleMatch(ruleId, "Deleted rule snapshot", expiresAt)))),
                NOW);
        TestRoles.asQuery();
    }

    private static SpanBuilder importantSpan(TraceId traceId) {
        return aSpan().traceId(traceId)
                .spanId(SPAN_ID)
                .name("important-op")
                .start(DAY.plus(Duration.ofMinutes(1)))
                .attributes(attributes()
                        .put("client_id", "shared")
                        .put("env", "prod")
                        .build());
    }

    private void seedOrdinary(TraceId traceId) {
        TestRoles.asIngester();
        spans.write(IngestBatchBuilder.aBatch()
                .receivedAt(RECEIVED)
                .span(
                        aSpan().traceId(traceId)
                                .spanId(SPAN_ID)
                                .name("ordinary-op")
                                .start(DAY.plus(Duration.ofMinutes(2)))
                                .build(),
                        "ordinary-svc")
                .build());
        TestRoles.asQuery();
    }

    private void dropOrdinary(TraceId traceId) {
        TestRoles.clear();
        jdbc.update("DELETE FROM tc.trace_attribute WHERE trace_id = :id", Map.of("id", traceId.toUuid()));
        jdbc.update("DELETE FROM tc.span WHERE trace_id = :id", Map.of("id", traceId.toUuid()));
        String service = traceId.equals(IMPORTANT) ? "important-svc" : "ordinary-svc";
        jdbc.update(
                "DELETE FROM tc.resource WHERE resource_hash = :hash",
                Map.of("hash", IngestBatchBuilder.resourceHashOf(service, null)));
    }

    private void cleanFixtures() {
        TestRoles.clear();
        List<UUID> ids = List.of(IMPORTANT.toUuid(), ORDINARY.toUuid(), THIRD.toUuid());
        jdbc.update("DELETE FROM tc.important_trace WHERE trace_id IN (:ids)", Map.of("ids", ids));
        jdbc.update("DELETE FROM tc.trace_attribute WHERE trace_id IN (:ids)", Map.of("ids", ids));
        jdbc.update("DELETE FROM tc.span WHERE trace_id IN (:ids)", Map.of("ids", ids));
        importantWriter.deleteOrphanedResources(100);
        clock.reset();
    }
}
