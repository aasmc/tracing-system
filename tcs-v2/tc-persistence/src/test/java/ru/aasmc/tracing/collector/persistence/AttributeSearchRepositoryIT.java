package ru.aasmc.tracing.collector.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder.aBatch;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterUtils;
import org.springframework.jdbc.core.namedparam.ParsedSql;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.testinfra.JdbcProbe;
import ru.aasmc.tracing.testinfra.TestRoles;

@PersistenceIT
class AttributeSearchRepositoryIT {

    private static final Duration WIDTH = Duration.ofMinutes(10);
    private static final Instant DAY = Instant.parse("2034-01-01T00:00:00Z");
    private static final KeyValue K1 = new KeyValue("search.k1", "v1");
    private static final KeyValue K2 = new KeyValue("search.k2", "v2");

    private final JdbcProbe probe = JdbcProbe.superuser();

    private final AttributeSearchRepository search;
    private final SpanBatchWriter writer;
    private final PartitionRepository partitions;

    AttributeSearchRepositoryIT(
            AttributeSearchRepository search, SpanBatchWriter writer, PartitionRepository partitions) {
        this.search = search;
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
    @DisplayName("поиск находит трейсы, чьи спаны вместе несут каждый критерий, с фильтром по времени")
    void given_criteriaAcrossSpans_when_search_then_onlyTracesWithAllCriteria() {
        writeSearchFixture(DAY);

        List<TraceId> matches = search.matchingTraces(
                List.of(K1, K2), DAY.minus(Duration.ofMinutes(1)), DAY, DAY.plus(Duration.ofHours(1)), 10);

        TraceId traceA = DomainIds.traceId("cc13000000000000000000000000000a");
        TraceId traceB = DomainIds.traceId("cc13000000000000000000000000000b");
        assertThat(matches).containsExactly(traceB, traceA);

        List<TraceId> narrowed = search.matchingTraces(
                List.of(K1, K2), DAY.minus(Duration.ofMinutes(1)), DAY.plusSeconds(120), DAY.plusSeconds(210), 10);
        assertThat(narrowed).containsExactly(traceB);

        List<TraceId> duplicatedCriterion = search.matchingTraces(
                List.of(K1, K2, K1), DAY.minus(Duration.ofMinutes(1)), DAY, DAY.plus(Duration.ofHours(1)), 10);
        assertThat(duplicatedCriterion).containsExactly(traceB, traceA);
    }

    @Test
    @DisplayName("курсорная постраничность обходит совпадения без пропусков и дубликатов")
    void given_moreMatchesThanOnePage_when_paging_then_noGapsOrDuplicates() {
        Instant day = Instant.parse("2034-03-01T00:00:00Z");
        writeSearchFixture(day);

        List<TraceId> pageOne = search.matchingTraces(
                List.of(K1), day.minus(Duration.ofMinutes(1)), day, day.plus(Duration.ofHours(1)), 2);
        assertThat(pageOne).hasSize(2);
        List<TraceId> pageTwo = search.matchingTraces(
                List.of(K1),
                day.minus(Duration.ofMinutes(1)),
                day,
                day.plus(Duration.ofHours(1)),
                pageOne.getLast(),
                2);

        List<TraceId> all = new ArrayList<>(pageOne);
        all.addAll(pageTwo);
        assertThat(all)
                .containsExactly(
                        DomainIds.traceId("cc13000000000000000000000000000c"),
                        DomainIds.traceId("cc13000000000000000000000000000b"),
                        DomainIds.traceId("cc13000000000000000000000000000a"));
    }

    @Test
    @DisplayName("поздние спаны не двигают трейсы между страницами: каждый трейс встречается ровно один раз")
    void given_lateSpans_when_paging_then_everyTraceAppearsExactlyOnce() {
        Instant day = Instant.parse("2034-04-01T00:00:00Z");
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(day, day.plus(Duration.ofHours(1)), WIDTH);
        TraceId traceA = DomainIds.traceId("cc13000000000000000000000000000a");
        TraceId traceB = DomainIds.traceId("cc13000000000000000000000000000b");
        TraceId traceC = DomainIds.traceId("cc13000000000000000000000000000c");
        writer.write(aBatch().receivedAt(day.plus(Duration.ofMinutes(10)))
                .searchableKeys("search.k1")
                .span(spanOf(traceA, "cc13000000000a11", day.plusSeconds(10)), "search-svc")
                .span(spanOf(traceB, "cc13000000000b11", day.plusSeconds(20)), "search-svc")
                .span(spanOf(traceC, "cc13000000000c11", day.plusSeconds(30)), "search-svc")
                .build());
        TestRoles.asQuery();

        List<TraceId> seen = new ArrayList<>();
        TraceId cursor = null;
        for (int page = 0; page < 5; page++) {
            List<TraceId> matches = cursor == null
                    ? search.matchingTraces(
                            List.of(K1), day.minus(Duration.ofMinutes(1)), day, day.plus(Duration.ofHours(1)), 1)
                    : search.matchingTraces(
                            List.of(K1),
                            day.minus(Duration.ofMinutes(1)),
                            day,
                            day.plus(Duration.ofHours(1)),
                            cursor,
                            1);
            if (matches.isEmpty()) {
                break;
            }
            TraceId last = matches.getFirst();
            seen.add(last);
            cursor = last;
            if (page == 0) {
                // поздний спан сдвигает агрегат уже возвращённого трейса C и ещё не возвращённого A
                TestRoles.asIngester();
                writer.write(aBatch().receivedAt(day.plus(Duration.ofMinutes(20)))
                        .searchableKeys("search.k1")
                        .span(spanOf(traceC, "cc13000000000c12", day.plusSeconds(5)), "search-svc")
                        .span(spanOf(traceA, "cc13000000000a12", day.plusSeconds(25)), "search-svc")
                        .build());
                TestRoles.asQuery();
            }
        }

        assertThat(seen).containsExactlyInAnyOrder(traceA, traceB, traceC);
        assertThat(seen).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("одинаковые микросекунды не меняют беззнаковый порядок trace ID и курсор")
    void given_equalMicrosecondStarts_when_pagingAcrossUnsignedIds_then_uuidByteOrder() {
        Instant day = Instant.parse("2034-05-01T00:00:00Z");
        TraceId low = DomainIds.traceId("00000000000000000000000000000001");
        TraceId middle = DomainIds.traceId("7fffffffffffffffffffffffffffffff");
        TraceId high = DomainIds.traceId("80000000000000000000000000000000");
        TraceId highest = DomainIds.traceId("ffffffffffffffffffffffffffffffff");
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(day, day.plus(Duration.ofHours(1)), WIDTH);
        writer.write(aBatch().receivedAt(day.plus(Duration.ofMinutes(5)))
                .searchableKeys("search.k1")
                .span(spanOf(low, "0000000000000001", day.plusNanos(123456001)), "unsigned-svc")
                .span(spanOf(middle, "0000000000000002", day.plusNanos(123456789)), "unsigned-svc")
                .span(spanOf(high, "0000000000000003", day.plusNanos(123456002)), "unsigned-svc")
                .span(spanOf(highest, "0000000000000004", day.plusNanos(123456998)), "unsigned-svc")
                .build());
        TestRoles.asQuery();

        List<TraceId> first = search.matchingTraces(
                List.of(K1), day.minus(Duration.ofMinutes(1)), day, day.plus(Duration.ofHours(1)), 2);
        List<TraceId> next = search.matchingTraces(
                List.of(K1), day.minus(Duration.ofMinutes(1)), day, day.plus(Duration.ofHours(1)), first.getLast(), 2);

        assertThat(first).containsExactly(highest, high);
        assertThat(next).containsExactly(middle, low);
    }

    @Test
    @DisplayName("оборванное соединение PostgreSQL сообщает недоступность, а не пустой результат")
    void given_terminatedConnection_when_search_then_storageFailure() throws SQLException {
        TestRoles.clear();
        try (Connection connection = probe.dataSource().getConnection()) {
            NamedParameterJdbcTemplate connectionJdbc =
                    new NamedParameterJdbcTemplate(new SingleConnectionDataSource(connection, true));
            int pid = Objects.requireNonNull(
                    connectionJdbc.queryForObject("SELECT pg_backend_pid()", Map.of(), Integer.class),
                    "backend pid returned no row");
            assertThat(probe.scalar(Boolean.class, "SELECT pg_terminate_backend(:pid)", Map.of("pid", pid)))
                    .isTrue();
            AttributeSearchRepository unavailable = new JdbcAttributeSearchRepository(connectionJdbc);

            assertThatThrownBy(() -> unavailable.matchingTraces(
                            List.of(K1), DAY.minus(Duration.ofMinutes(1)), DAY, DAY.plus(Duration.ofHours(1)), 1))
                    .isInstanceOf(DataAccessResourceFailureException.class);
        }
    }

    private static ru.aasmc.tracing.collector.domain.trace.Span spanOf(TraceId traceId, String spanId, Instant start) {
        return aSpan().traceId(traceId)
                .spanId(spanId)
                .name("op")
                .start(start)
                .attributes(attributes().put("search.k1", "v1").build())
                .build();
    }

    @Test
    @DisplayName("поисковый запрос репозитория использует индекс атрибутов и отсекает партиции при исполнении")
    void given_partitionsBelowTheReceiveBound_when_explainRepositoryQuery_then_indexScanAndExecutionPruning() {
        Instant day = Instant.parse("2034-02-01T00:00:00Z");
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(day, day.plus(Duration.ofMinutes(40)), WIDTH);
        TestRoles.asQuery();
        writeSearchFixture(day.plus(Duration.ofMinutes(20)));

        // собственный оператор репозитория: именованные параметры разворачиваются Spring'ом в позиционные,
        // затем нумеруются как $n для PREPARE; принудительный generic-план откладывает отсечение партиций
        // до исполнителя, где известны значения параметров (EXPLAIN (ANALYZE, GENERIC_PLAN) PostgreSQL
        // запрещает, поэтому используется PREPARE + plan_cache_mode на одном соединении)
        List<String> plan;
        try (Connection connection = probe.dataSource().getConnection()) {
            ParsedSql parsed = NamedParameterUtils.parseSqlStatement(JdbcAttributeSearchRepository.FIRST_PAGE);
            String positional = NamedParameterUtils.substituteNamedParameters(parsed, new MapSqlParameterSource());
            StringBuilder numbered = new StringBuilder();
            int parameter = 0;
            for (char c : positional.toCharArray()) {
                if (c == '?') {
                    numbered.append('$').append(++parameter);
                } else {
                    numbered.append(c);
                }
            }
            try (Statement statement = connection.createStatement()) {
                statement.execute("SET enable_seqscan = off");
                statement.execute("SET plan_cache_mode = force_generic_plan");
                statement.execute("""
                        PREPARE tc_search_plan(text[], text[], timestamptz, timestamptz, timestamptz, int, int) AS
                        """ + numbered);
                List<String> lines = new ArrayList<>();
                try (ResultSet rows = statement.executeQuery("""
                        EXPLAIN ANALYZE EXECUTE tc_search_plan(ARRAY['search.k1', 'search.k2'], ARRAY['v1', 'v2'],
                                '2034-02-01 00:10:00+00', '2034-02-01 00:00:00+00', '2034-02-01 01:00:00+00',
                                2, 10)
                        """)) {
                    while (rows.next()) {
                        lines.add(rows.getString(1));
                    }
                }
                statement.execute("DEALLOCATE tc_search_plan");
                statement.execute("RESET enable_seqscan");
                statement.execute("RESET plan_cache_mode");
                plan = lines;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("EXPLAIN of the search query failed", e);
        }

        String planText = String.join("\n", plan);
        assertThat(planText).containsPattern("Subplans Removed: [1-9]");
        assertThat(planText).doesNotContain("trace_attribute_p20340201t000000000000");
        assertThat(planText).contains("trace_attribute_p20340201t003000000000");
        // PostgreSQL переименовывает индексы ограничений на присоединённых партициях, поэтому план показывает
        // двойника trace_attribute_uk для партиции: <partition>_key_value_…_key
        assertThat(planText).containsPattern("Index (Only )?Scan (using|on) trace_attribute_p\\w*key_value\\w*_key");
    }

    /**
     * Трейсы A (первый критерий на одном спане, второй — на более позднем), B (оба критерия на одном спане) и C
     * (только первый критерий), принятые одним пакетом через десять минут после полуночи заданного дня.
     */
    private void writeSearchFixture(Instant day) {
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(day.minus(Duration.ofMinutes(10)), day.plus(Duration.ofHours(1)), WIDTH);
        writer.write(aBatch().receivedAt(day.plus(Duration.ofMinutes(10)))
                .searchableKeys("search.k1", "search.k2")
                .span(
                        aSpan().traceId(DomainIds.traceId("cc13000000000000000000000000000a"))
                                .spanId("cc13000000000a01")
                                .name("a-first")
                                .start(day.plusSeconds(60))
                                .attributes(attributes().put("search.k1", "v1").build())
                                .build(),
                        "search-svc")
                .span(
                        aSpan().traceId(DomainIds.traceId("cc13000000000000000000000000000a"))
                                .spanId("cc13000000000a02")
                                .name("a-second")
                                .start(day.plusSeconds(240))
                                .attributes(attributes().put("search.k2", "v2").build())
                                .build(),
                        "search-svc")
                .span(
                        aSpan().traceId(DomainIds.traceId("cc13000000000000000000000000000b"))
                                .spanId("cc13000000000b01")
                                .name("b-both")
                                .start(day.plusSeconds(180))
                                .attributes(attributes()
                                        .put("search.k1", "v1")
                                        .put("search.k2", "v2")
                                        .build())
                                .build(),
                        "search-svc")
                .span(
                        aSpan().traceId(DomainIds.traceId("cc13000000000000000000000000000c"))
                                .spanId("cc13000000000c01")
                                .name("c-only-one")
                                .start(day.plusSeconds(120))
                                .attributes(attributes().put("search.k1", "v1").build())
                                .build(),
                        "search-svc")
                .build());
        TestRoles.asQuery();
    }
}
