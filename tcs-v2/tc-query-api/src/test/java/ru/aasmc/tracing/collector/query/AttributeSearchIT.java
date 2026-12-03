package ru.aasmc.tracing.collector.query;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TestIds;
import ru.aasmc.tracing.testinfra.TestRoles;

@QueryApiIT(properties = "tcs.retention.window=1h")
class AttributeSearchIT {

    private static final Duration WIDTH = Duration.ofMinutes(10);
    private static final Instant DAY = Instant.parse("2035-04-01T00:00:00Z");
    private static final Instant NOW = DAY.plus(Duration.ofHours(2));
    private static final String SEARCH_KEY = "tcs.test.search-key";

    private final AttributeSearch search;
    private final SpanBatchWriter writer;
    private final PartitionRepository partitions;
    private final MutableClock clock;

    AttributeSearchIT(
            AttributeSearch search, SpanBatchWriter writer, PartitionRepository partitions, MutableClock clock) {
        this.search = search;
        this.writer = writer;
        this.partitions = partitions;
        this.clock = clock;
    }

    @BeforeEach
    void freezeClock() {
        TestRoles.asQuery();
        clock.setInstant(NOW);
    }

    @AfterEach
    void resetClock() {
        TestRoles.clear();
        clock.reset();
    }

    @Test
    @DisplayName(
            "отсутствующие параметры по умолчанию означают начало окна хранения, текущий момент и размер страницы по умолчанию")
    void given_onlyCriteria_when_parsed_then_windowDefaults() {
        KeyValue criterion = new KeyValue(SEARCH_KEY, TestIds.name("v"));

        SearchCriteria criteria = search.parseCriteria(List.of(criterion), null, null, null, null);

        assertThat(criteria.criteria()).containsExactly(criterion);
        assertThat(criteria.from()).isEqualTo(NOW.minus(Duration.ofHours(1)));
        assertThat(criteria.to()).isEqualTo(NOW);
        assertThat(criteria.limit()).isEqualTo(20);
        assertThat(criteria.cursor()).isNull();
        assertThat(criteria.warnings()).isEmpty();
    }

    @Test
    @DisplayName("начало раньше окна хранения обрезается по началу окна с предупреждением")
    void given_fromBeforeWindow_when_parsed_then_clampedWithWarning() {
        SearchCriteria criteria = search.parseCriteria(
                List.of(new KeyValue(SEARCH_KEY, TestIds.name("v"))), DAY.toString(), null, null, null);

        assertThat(criteria.from()).isEqualTo(NOW.minus(Duration.ofHours(1)));
        assertThat(criteria.warnings()).hasSize(1);
    }

    @Test
    @DisplayName("диапазон целиком раньше окна хранения даёт пустую страницу с предупреждением, а не ошибку")
    void given_rangeBeforeWindow_when_searched_then_emptyPageWithWarning() {
        SearchCriteria criteria = search.parseCriteria(
                List.of(new KeyValue(SEARCH_KEY, TestIds.name("v"))),
                DAY.toString(),
                DAY.plus(Duration.ofMinutes(30)).toString(),
                null,
                null);

        assertThat(criteria.warnings()).hasSize(1);
        assertThat(criteria.from()).isEqualTo(criteria.to());

        TraceSearchPage page = search.search(criteria);

        assertThat(page.traces()).isEmpty();
        assertThat(page.nextCursor()).isNull();
    }

    @Test
    @DisplayName("размер страницы вне допустимого диапазона обрезается по границе с предупреждением")
    void given_limitOutsideRange_when_parsed_then_clampedWithWarning() {
        KeyValue criterion = new KeyValue(SEARCH_KEY, TestIds.name("v"));

        SearchCriteria tooLarge = search.parseCriteria(List.of(criterion), null, null, 1000, null);
        SearchCriteria tooSmall = search.parseCriteria(List.of(criterion), null, null, 0, null);

        assertThat(tooLarge.limit()).isEqualTo(100);
        assertThat(tooLarge.warnings()).hasSize(1);
        assertThat(tooSmall.limit()).isEqualTo(1);
        assertThat(tooSmall.warnings()).hasSize(1);
    }

    @Test
    @DisplayName("повторные критерии считаются один раз")
    void given_repeatedCriteria_when_parsed_then_countedOnce() {
        KeyValue criterion = new KeyValue(SEARCH_KEY, TestIds.name("v"));

        SearchCriteria criteria = search.parseCriteria(List.of(criterion, criterion), null, null, null, null);

        assertThat(criteria.criteria()).containsExactly(criterion);
    }

    @Test
    @DisplayName("поиск без критериев отклоняется")
    void given_noCriteria_when_parsed_then_rejected() {
        assertThatThrownBy(() -> search.parseCriteria(List.of(), null, null, null, null))
                .isInstanceOfSatisfying(
                        QueryViolationException.class,
                        exception -> assertThat(exception.code()).isEqualTo(QueryErrorCode.NO_CRITERIA));
    }

    @Test
    @DisplayName("критериев больше настроенного максимума — отклоняются")
    void given_tooManyCriteria_when_parsed_then_rejected() {
        List<KeyValue> criteria = IntStream.range(0, 9)
                .mapToObj(i -> new KeyValue(SEARCH_KEY + "-" + i, "v"))
                .toList();

        assertThatThrownBy(() -> search.parseCriteria(criteria, null, null, null, null))
                .isInstanceOfSatisfying(
                        QueryViolationException.class,
                        exception -> assertThat(exception.code()).isEqualTo(QueryErrorCode.TOO_MANY_CRITERIA));
    }

    @Test
    @DisplayName("неразбираемые или перевёрнутые границы времени отклоняются")
    void given_invalidTimeRange_when_parsed_then_rejected() {
        KeyValue criterion = new KeyValue(SEARCH_KEY, TestIds.name("v"));

        assertThatThrownBy(() -> search.parseCriteria(List.of(criterion), "yesterday", null, null, null))
                .isInstanceOfSatisfying(
                        QueryViolationException.class,
                        exception -> assertThat(exception.code()).isEqualTo(QueryErrorCode.INVALID_TIME_RANGE));
        assertThatThrownBy(() -> search.parseCriteria(
                        List.of(criterion), NOW.toString(), NOW.minusSeconds(1).toString(), null, null))
                .isInstanceOfSatisfying(
                        QueryViolationException.class,
                        exception -> assertThat(exception.code()).isEqualTo(QueryErrorCode.INVALID_TIME_RANGE));
    }

    @Test
    @DisplayName("курсор, который не декодируется, отклоняется")
    void given_invalidCursor_when_parsed_then_rejected() {
        KeyValue criterion = new KeyValue(SEARCH_KEY, TestIds.name("v"));
        // валидный base64url, но не 32 hex-символа идентификатора трейса
        String notHex = Base64.getUrlEncoder().withoutPadding().encodeToString("garbage".getBytes(UTF_8));
        String shortHex = Base64.getUrlEncoder().withoutPadding().encodeToString("00ff".getBytes(UTF_8));

        for (String cursor : List.of("not a cursor", notHex, shortHex)) {
            assertThatThrownBy(() -> search.parseCriteria(List.of(criterion), null, null, null, cursor))
                    .isInstanceOfSatisfying(
                            QueryViolationException.class,
                            exception -> assertThat(exception.code()).isEqualTo(QueryErrorCode.INVALID_CURSOR));
        }
    }

    @Test
    @DisplayName("вручную собранные критерии всё равно проверяют свои инварианты")
    void given_invalidParts_when_criteriaConstructed_then_rejected() {
        KeyValue criterion = new KeyValue(SEARCH_KEY, TestIds.name("v"));
        Instant from = DAY.plus(Duration.ofHours(1));

        assertThatThrownBy(() -> new SearchCriteria(List.of(), from, NOW, 1, null, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SearchCriteria(List.of(criterion), NOW, from, 1, null, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SearchCriteria(List.of(criterion), from, NOW, 0, null, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("закодированный курсор разбирается обратно в ту же позицию")
    void given_cursor_when_encodedAndParsed_then_roundTrips() {
        Cursor cursor = new Cursor(TestTraces.traceId());

        assertThat(Cursor.parse(cursor.encode())).isEqualTo(cursor);
    }

    @Test
    @DisplayName("совпавшие трейсы отдаются страницами по убыванию идентификатора, пока курсор не исчерпан")
    void given_threeMatchingTraces_when_searchedPageByPage_then_idOrderAndCursorRoundTrip() {
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(3)), WIDTH);
        String value = TestIds.name("v");
        TraceId first = seedMatch(value, DAY.plus(Duration.ofHours(1)).plusSeconds(10), "op-a");
        TraceId second = seedMatch(value, DAY.plus(Duration.ofHours(1)).plusSeconds(20), "op-b");
        TraceId third = seedMatch(value, DAY.plus(Duration.ofHours(1)).plusSeconds(30), "op-c");
        // страницы идут по убыванию идентификатора трейса, а не по времени спанов
        List<TraceId> byIdDesc = new ArrayList<>(List.of(first, second, third));
        byIdDesc.sort(Comparator.reverseOrder());
        TestRoles.asQuery();

        SearchCriteria firstPage = search.parseCriteria(
                List.of(new KeyValue(SEARCH_KEY, value)),
                DAY.plus(Duration.ofHours(1)).toString(),
                NOW.toString(),
                1,
                null);
        TraceSearchPage page1 = search.search(firstPage);

        assertThat(page1.traces())
                .extracting(TraceSummaryView::traceId)
                .containsExactly(byIdDesc.get(0).toHex());
        assertThat(page1.traces().getFirst().serviceNames()).containsExactly("search-svc");
        assertThat(page1.traces().getFirst().spanCount()).isEqualTo(1);
        assertThat(page1.nextCursor()).isNotNull();

        TraceSearchPage page2 = search.search(search.parseCriteria(
                List.of(new KeyValue(SEARCH_KEY, value)),
                DAY.plus(Duration.ofHours(1)).toString(),
                NOW.toString(),
                1,
                page1.nextCursor()));
        assertThat(page2.traces())
                .extracting(TraceSummaryView::traceId)
                .containsExactly(byIdDesc.get(1).toHex());
        assertThat(page2.nextCursor()).isNotNull();

        TraceSearchPage page3 = search.search(search.parseCriteria(
                List.of(new KeyValue(SEARCH_KEY, value)),
                DAY.plus(Duration.ofHours(1)).toString(),
                NOW.toString(),
                1,
                page2.nextCursor()));
        assertThat(page3.traces())
                .extracting(TraceSummaryView::traceId)
                .containsExactly(byIdDesc.get(2).toHex());
        assertThat(page3.nextCursor()).isNull();
    }

    @Test
    @DisplayName("значение, которого нет ни у кого, даёт пустую страницу без курсора")
    void given_unmatchedValue_when_searched_then_emptyPage() {
        SearchCriteria criteria = search.parseCriteria(
                List.of(new KeyValue(SEARCH_KEY, TestIds.name("unmatched"))), null, null, null, null);

        TraceSearchPage page = search.search(criteria);

        assertThat(page.traces()).isEmpty();
        assertThat(page.nextCursor()).isNull();
    }

    @Test
    @DisplayName("ключи атрибутов отдаются из кэша, пока не истёк его срок")
    void given_indexedKeys_when_listedWithinTtl_then_cachedUntilExpiry() {
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(3)), WIDTH);
        String firstKey = TestIds.name("key-a");
        String secondKey = TestIds.name("key-b");
        seedKey(firstKey, DAY.plus(Duration.ofHours(1)).plusSeconds(40));
        TestRoles.asQuery();
        assertThat(search.attributeKeys()).contains(firstKey);

        TestRoles.asIngester();
        seedKey(secondKey, DAY.plus(Duration.ofHours(1)).plusSeconds(50));
        TestRoles.asQuery();
        // в пределах TTL ответ приходит из кэша и ещё не знает о только что записанном ключе
        assertThat(search.attributeKeys()).contains(firstKey).doesNotContain(secondKey);

        clock.advance(Duration.ofSeconds(31));
        assertThat(search.attributeKeys()).contains(firstKey, secondKey);
    }

    private void seedKey(String key, Instant start) {
        writer.write(IngestBatchBuilder.aBatch()
                .receivedAt(start.plus(Duration.ofMinutes(5)))
                .searchableKeys(key)
                .span(
                        aSpan().traceId(TestTraces.traceId())
                                .spanId(TestTraces.spanId().toHex())
                                .name("key-op")
                                .start(start)
                                .attributes(attributes().put(key, "v").build())
                                .build(),
                        "search-svc")
                .build());
    }

    private TraceId seedMatch(String value, Instant start, String spanName) {
        TraceId traceId = TestTraces.traceId();
        writer.write(IngestBatchBuilder.aBatch()
                .receivedAt(start.plus(Duration.ofMinutes(5)))
                .searchableKeys(SEARCH_KEY)
                .span(
                        aSpan().traceId(traceId)
                                .spanId(TestTraces.spanId().toHex())
                                .name(spanName)
                                .start(start)
                                .duration(Duration.ofMillis(5))
                                .attributes(attributes().put(SEARCH_KEY, value).build())
                                .build(),
                        "search-svc")
                .build());
        return traceId;
    }
}
