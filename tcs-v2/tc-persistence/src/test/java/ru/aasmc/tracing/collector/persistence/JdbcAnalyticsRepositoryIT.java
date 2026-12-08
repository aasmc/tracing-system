package ru.aasmc.tracing.collector.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder.aBatch;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.testinfra.JdbcProbe;
import ru.aasmc.tracing.testinfra.TestRoles;

@PersistenceIT
class JdbcAnalyticsRepositoryIT {

    private static final Instant DAY = Instant.parse("2037-01-01T00:00:00Z");
    private static final Instant RECEIVED = DAY.plus(Duration.ofMinutes(5));
    private static final Instant TO = DAY.plus(Duration.ofHours(1));
    private static final KeyValue K1 = new KeyValue("analytics.k1", "v1");
    private static final KeyValue K2 = new KeyValue("analytics.k2", "v2");
    private static final KeyValue TRUNCATION = new KeyValue("analytics.k1", "truncate");

    private final JdbcAnalyticsRepository repository;
    private final SpanBatchWriter writer;
    private final PartitionRepository partitions;
    private final List<TraceId> traces = new ArrayList<>();
    private final List<UUID> operations = new ArrayList<>();
    private final TraceId first = TraceId.fromUuid(UUID.randomUUID());
    private final TraceId second = TraceId.fromUuid(UUID.randomUUID());
    private final TraceId third = TraceId.fromUuid(UUID.randomUUID());

    JdbcAnalyticsRepositoryIT(
            JdbcAnalyticsRepository repository, SpanBatchWriter writer, PartitionRepository partitions) {
        this.repository = repository;
        this.writer = writer;
        this.partitions = partitions;
        traces.addAll(List.of(first, second, third));
    }

    @BeforeEach
    void setUp() {
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, TO.plus(Duration.ofHours(1)), Duration.ofMinutes(10));
        TestRoles.asQuery();
    }

    @AfterEach
    void cleanUp() {
        TestRoles.clear();
        if (!operations.isEmpty()) {
            JdbcProbe.superuser()
                    .update("DELETE FROM tc.operation_instance WHERE id IN (:ids)", Map.of("ids", operations));
        }
        if (!traces.isEmpty()) {
            JdbcProbe.superuser()
                    .update("DELETE FROM tc.trace_attribute WHERE trace_id IN (:ids)", Map.of("ids", ids(traces)));
            JdbcProbe.superuser().update("DELETE FROM tc.span WHERE trace_id IN (:ids)", Map.of("ids", ids(traces)));
        }
    }

    @Test
    @DisplayName("trace scalar и groups выполняют AND, дедупликацию spans, multi-values и точные границы")
    void traceScalarAndGroups() {
        writeTraces();
        AnalyticsWindow window = window(DAY, TO);

        assertThat(repository.traces(window, List.of())).isEqualTo(new AnalyticsAggregate(3, 2));
        assertThat(repository.traces(window, List.of(K1, K2))).isEqualTo(new AnalyticsAggregate(2, 1));
        assertThat(repository.traces(window, List.of(K1, K1, K2))).isEqualTo(new AnalyticsAggregate(2, 1));
        assertThat(repository.traces(window(DAY.plus(Duration.ofHours(1)), TO.plus(Duration.ofHours(1))), List.of()))
                .isEqualTo(AnalyticsAggregate.ZERO);

        assertThat(repository.traceGroups(window, List.of(), "analytics.group"))
                .containsExactly(
                        new AnalyticsGroup("g1", 2, 1), new AnalyticsGroup("g2", 1, 1), new AnalyticsGroup("g3", 1, 1));
        assertThat(repository.attributeValues("analytics.group", "g", 2)).containsExactly("g1", "g2");
        assertThat(repository.attributeValues("analytics.group", "g2", 20)).containsExactly("g2");
    }

    @Test
    @DisplayName(
            "operation scalar читает проекцию по definition и member criteria, а groups считают multi-values один раз")
    void operationScalarAndGroups() {
        writeTraces();
        UUID login = operation("analytics.login", DAY, true, List.of("login"), List.of(first, second, third));
        operation("analytics.other", DAY, false, List.of("other"), List.of(first));
        AnalyticsWindow window = window(DAY, TO);

        assertThat(repository.operations(window, List.of(), null)).isEqualTo(new AnalyticsAggregate(2, 1));
        assertThat(repository.operations(window, List.of(), "analytics.login")).isEqualTo(new AnalyticsAggregate(1, 1));
        assertThat(repository.operations(window, List.of(K1, K2), "analytics.login"))
                .isEqualTo(new AnalyticsAggregate(1, 1));
        assertThat(repository.operationGroups(window, List.of(), "analytics.login", "analytics.group"))
                .containsExactly(
                        new AnalyticsGroup("g1", 1, 1), new AnalyticsGroup("g2", 1, 1), new AnalyticsGroup("g3", 1, 1));
        assertThat(repository.operations(window(DAY.plusSeconds(45), TO), List.of(), "analytics.login"))
                .isEqualTo(AnalyticsAggregate.ZERO);
        assertThat(operations).contains(login);
    }

    @Test
    @DisplayName("external trace IDs ограничивают scalar и membership, а пустой набор не обращается к projection")
    void externalTraceIdsAndWindowedMembers() {
        writeTraces();
        UUID login = operation("analytics.login", DAY, true, List.of("login"), List.of(first, second, third));
        operation("analytics.other", DAY, false, List.of("other"), List.of(first));
        AnalyticsWindow window = window(DAY, TO);

        assertThat(repository.operationsForTraces("analytics.login", ids(List.of(first, second))))
                .isEqualTo(new AnalyticsAggregate(1, 1));
        assertThat(repository.operationsForTraces("analytics.other", ids(List.of(first))))
                .isEqualTo(new AnalyticsAggregate(1, 0));
        assertThat(repository.operationsForTraces("analytics.login", List.of())).isEqualTo(AnalyticsAggregate.ZERO);
        assertThat(repository.operationsForTraces("missing", ids(List.of(first))))
                .isEqualTo(AnalyticsAggregate.ZERO);
        assertThat(repository.operationMembers(window, "analytics.login"))
                .hasSize(3)
                .allMatch(member -> member.operationId().equals(login) && member.hasErrors());
        assertThat(repository.operationMembersForTraces("analytics.login", ids(List.of(first, second))))
                .hasSize(2);
        assertThat(repository.operationMembersForTraces("analytics.login", List.of()))
                .isEmpty();
        assertThat(repository.operationMembers(window(DAY.plusSeconds(45), TO), "analytics.login"))
                .isEmpty();
    }

    @Test
    @DisplayName("групповой запрос возвращает не более двадцати одной группы для обнаружения truncation")
    void traceGroupsAreBounded() {
        List<Span> spans = new ArrayList<>();
        for (int index = 0; index < 21; index++) {
            TraceId traceId = TraceId.fromUuid(UUID.randomUUID());
            traces.add(traceId);
            spans.add(span(
                    traceId,
                    DAY.plusSeconds(index),
                    attributes()
                            .put("analytics.k1", "truncate")
                            .put("analytics.group", "t%02d".formatted(index))
                            .build()));
        }
        writeSpans(spans);

        List<AnalyticsGroup> groups = repository.traceGroups(window(DAY, TO), List.of(TRUNCATION), "analytics.group");

        assertThat(groups).hasSize(21);
        assertThat(groups.getFirst().value()).isEqualTo("t00");
        assertThat(groups.getLast().value()).isEqualTo("t20");
    }

    @Test
    @DisplayName("EXPLAIN ANALYZE подтверждает исполнимость статического scalar SQL с именованными параметрами")
    void explainTraceScalar() {
        writeTraces();
        String sql = """
                EXPLAIN (ANALYZE)
                %s
                """.formatted(JdbcAnalyticsRepository.TRACE_SCALAR);
        Map<String, Object> parameters = Map.of(
                "keys", JdbcArrays.of("text", new String[] {"analytics.k1"}),
                "values", JdbcArrays.of("text", new String[] {"v1"}),
                "criteriaCount", 1,
                "receivedFrom", Timestamp.from(DAY),
                "from", Timestamp.from(DAY),
                "to", Timestamp.from(TO));

        String plan = String.join("\n", JdbcProbe.superuser().strings(sql, parameters));

        assertThat(plan).contains("trace_attribute", "span_p");
        assertThat(JdbcAnalyticsRepository.TRACE_GROUPS).contains("LIMIT 21", "SELECT DISTINCT");
    }

    private void writeTraces() {
        writeSpans(List.of(
                span(
                        first,
                        DAY.plusSeconds(10),
                        attributes()
                                .put("analytics.k1", "v1")
                                .put("analytics.group", "g1")
                                .build()),
                span(
                        first,
                        DAY.plusSeconds(20),
                        attributes()
                                .put("analytics.k2", "v2")
                                .put("analytics.group", "g1")
                                .build()),
                errorSpan(
                        first,
                        DAY.plusSeconds(30),
                        attributes().put("analytics.group", "g2").build()),
                span(
                        second,
                        DAY.plusSeconds(40),
                        attributes()
                                .put("analytics.k1", "v1")
                                .put("analytics.k2", "v2")
                                .put("analytics.group", "g1")
                                .build()),
                errorSpan(
                        third,
                        DAY.plusSeconds(50),
                        attributes()
                                .put("analytics.k1", "v1")
                                .put("analytics.group", "g3")
                                .build())));
    }

    private void writeSpans(List<Span> spans) {
        TestRoles.asIngester();
        var batch = aBatch().receivedAt(RECEIVED).searchableKeys("analytics.k1", "analytics.k2", "analytics.group");
        spans.forEach(span -> batch.span(span, "analytics-test"));
        writer.write(batch.build());
        TestRoles.asQuery();
    }

    private UUID operation(
            String definition, Instant startedAt, boolean errors, List<String> primaryValues, List<TraceId> members) {
        UUID id = UUID.randomUUID();
        operations.add(id);
        String json = primaryValues.stream()
                .map(value -> "\"" + value + "\"")
                .toList()
                .toString();
        JdbcProbe.superuser()
                .update(
                        """
                INSERT INTO tc.operation_instance
                    (id, definition_name, primary_values, started_at, ended_at, has_errors, truncated, updated_at)
                VALUES (:id, :definition, :primaryValues::jsonb, :startedAt, :endedAt, :errors, false, :now)
                """,
                        Map.of(
                                "id", id,
                                "definition", definition,
                                "primaryValues", json,
                                "startedAt", Timestamp.from(startedAt),
                                "endedAt", Timestamp.from(startedAt.plusSeconds(60)),
                                "errors", errors,
                                "now", Timestamp.from(RECEIVED)));
        for (TraceId member : members) {
            JdbcProbe.superuser()
                    .update(
                            """
                    INSERT INTO tc.operation_trace
                        (operation_id, trace_id, trace_started_at, has_errors, is_important)
                    VALUES (:id, :traceId, :startedAt, :errors, false)
                    """,
                            Map.of(
                                    "id",
                                    id,
                                    "traceId",
                                    member.toUuid(),
                                    "startedAt",
                                    Timestamp.from(startedAt),
                                    "errors",
                                    errors));
        }
        return id;
    }

    private static AnalyticsWindow window(Instant from, Instant to) {
        return new AnalyticsWindow(from.minus(Duration.ofMinutes(1)), from, to);
    }

    private static Span span(
            TraceId traceId, Instant start, ru.aasmc.tracing.collector.domain.attribute.Attributes attrs) {
        return aSpan().traceId(traceId)
                .spanId(new ru.aasmc.tracing.collector.domain.trace.SpanId(
                                UUID.randomUUID().getLeastSignificantBits())
                        .toHex())
                .start(start)
                .attributes(attrs)
                .build();
    }

    private static Span errorSpan(
            TraceId traceId, Instant start, ru.aasmc.tracing.collector.domain.attribute.Attributes attrs) {
        return aSpan().traceId(traceId)
                .spanId(new ru.aasmc.tracing.collector.domain.trace.SpanId(
                                UUID.randomUUID().getLeastSignificantBits())
                        .toHex())
                .start(start)
                .attributes(attrs)
                .error()
                .build();
    }

    private static List<UUID> ids(List<TraceId> traces) {
        return traces.stream().map(TraceId::toUuid).toList();
    }
}
