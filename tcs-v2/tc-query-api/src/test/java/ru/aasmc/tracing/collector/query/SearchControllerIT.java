package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.collector.testmodel.domain.IdpScenario;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TestIds;
import ru.aasmc.tracing.testinfra.TestJwtIssuer;
import ru.aasmc.tracing.testinfra.TestRoles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Поиск трейсов по атрибутам по HTTP: динамические ключи {@code attr.*} с точками, семантика «И»,
 * постраничность через {@code nextCursor}, заголовки {@code Warning} при обрезании параметров и коды ошибок.
 * Данные лежат в дальнем будущем, часы заморожены на момент после них, поэтому окно поиска задаётся явно.
 */
@QueryApiIT(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
class SearchControllerIT {

    private static final Duration WIDTH = Duration.ofMinutes(10);
    private static final Instant DAY = Instant.parse("2036-04-01T00:00:00Z");
    private static final Instant NOW = DAY.plus(Duration.ofHours(1));

    private final TestRestTemplate rest;
    private final TestJwtIssuer issuer;
    private final ObjectMapper mapper;
    private final SpanBatchWriter writer;
    private final PartitionRepository partitions;
    private final MutableClock clock;

    SearchControllerIT(
            TestRestTemplate rest,
            TestJwtIssuer issuer,
            ObjectMapper mapper,
            SpanBatchWriter writer,
            PartitionRepository partitions,
            MutableClock clock) {
        this.rest = rest;
        this.issuer = issuer;
        this.mapper = mapper;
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
    @DisplayName("критерии с точками в ключе и семантика «И» оставляют только трейсы с обоими значениями")
    void given_dottedKeysAndTwoCriteria_when_searched_then_andSemantics() {
        IdpLoginFixture.Login login = new IdpLoginFixture(writer, partitions).seed(DAY);

        JsonNode bySession = search("attr." + IdpScenario.SESSION_KEY + "=" + login.session() + "&from=" + DAY + "&to="
                + DAY.plus(Duration.ofHours(1)));
        assertThat(traceIds(bySession))
                .containsExactlyInAnyOrder(login.t1().toHex(), login.t2().toHex());

        JsonNode byBoth = search("attr." + IdpScenario.SESSION_KEY + "=" + login.session()
                + "&attr.user_id=" + login.user()
                + "&attr.client_id=" + login.client()
                + "&from=" + DAY + "&to=" + DAY.plus(Duration.ofHours(1)));
        // client_id есть только у T1 и T3, сессия — у T1 и T2: пересечение — только T1
        assertThat(traceIds(byBoth)).containsExactly(login.t1().toHex());
    }

    @Test
    @DisplayName("страницы идут по убыванию идентификатора трейса независимо от времени совпадения")
    void given_differentMatchTimes_when_pagedByCursor_then_orderIsTraceIdDescending() {
        String value = TestIds.name("v");
        // времена совпадения разные, но порядок страниц от них не зависит: ключ сортировки — только trace_id
        List<String> idsDescending = new ArrayList<>(List.of(
                        seedMatch(value, DAY.plusSeconds(10)).toHex(),
                        seedMatch(value, DAY.plusSeconds(20)).toHex(),
                        seedMatch(value, DAY.plusSeconds(30)).toHex()))
                .stream().sorted(Comparator.reverseOrder()).toList();
        String base = "attr.tcs.test.search-key=" + value + "&from=" + DAY + "&to=" + NOW + "&limit=1";

        JsonNode page1 = search(base);
        assertThat(traceIds(page1)).containsExactly(idsDescending.get(0));
        String cursor1 = page1.get("nextCursor").asString();
        assertThat(cursor1).isNotBlank();

        JsonNode page2 = search(base + "&cursor=" + cursor1);
        assertThat(traceIds(page2)).containsExactly(idsDescending.get(1));

        JsonNode page3 = search(base + "&cursor=" + page2.get("nextCursor").asString());
        assertThat(traceIds(page3)).containsExactly(idsDescending.get(2));
        assertThat(page3.get("nextCursor").isNull()).isTrue();
    }

    @Test
    @DisplayName("один ключ с двумя значениями — это «И» по спанам трейса, точный повтор безвреден")
    void given_repeatedKeyValues_when_searched_then_andAcrossSpansAndDuplicatesIgnored() {
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(3)), WIDTH);
        String key = "tcs.test.multi-key";
        String first = TestIds.name("v1");
        String second = TestIds.name("v2");
        TraceId bothValues = TestTraces.traceId();
        TraceId onlyFirst = TestTraces.traceId();
        writer.write(IngestBatchBuilder.aBatch()
                .receivedAt(DAY.plus(Duration.ofMinutes(5)))
                .searchableKeys(key)
                .span(
                        aSpan().traceId(bothValues)
                                .spanId(TestTraces.spanId().toHex())
                                .name("first-span")
                                .start(DAY.plusSeconds(10))
                                .attributes(attributes().put(key, first).build())
                                .build(),
                        "multi-svc")
                .span(
                        aSpan().traceId(bothValues)
                                .spanId(TestTraces.spanId().toHex())
                                .parent(TestTraces.spanId())
                                .name("second-span")
                                .start(DAY.plusSeconds(20))
                                .attributes(attributes().put(key, second).build())
                                .build(),
                        "multi-svc")
                .span(
                        aSpan().traceId(onlyFirst)
                                .spanId(TestTraces.spanId().toHex())
                                .name("single-span")
                                .start(DAY.plusSeconds(30))
                                .attributes(attributes().put(key, first).build())
                                .build(),
                        "multi-svc")
                .build());
        TestRoles.asQuery();
        String range = "&from=" + DAY + "&to=" + NOW;

        // значения одного ключа соединяются по «И»: подходит только трейс, чьи спаны несут оба
        JsonNode both = search("attr." + key + "=" + first + "&attr." + key + "=" + second + range);
        assertThat(traceIds(both)).containsExactly(bothValues.toHex());

        // точный повтор значения считается один раз и ничего не меняет
        JsonNode duplicate = search("attr." + key + "=" + first + "&attr." + key + "=" + first + range);
        assertThat(traceIds(duplicate)).containsExactlyInAnyOrder(bothValues.toHex(), onlyFirst.toHex());
    }

    @Test
    @DisplayName("начало раньше окна хранения обрезается с заголовком Warning, а ответ остаётся успешным")
    void given_fromBeforeWindow_when_searched_then_warningHeader() {
        IdpLoginFixture.Login login = new IdpLoginFixture(writer, partitions).seed(DAY);

        ResponseEntity<String> response = get("/api/v2/traces?attr." + IdpScenario.SESSION_KEY + "=" + login.session()
                + "&from=2020-01-01T00:00:00Z&to=" + DAY.plus(Duration.ofHours(1)));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().get("Warning"))
                .isNotNull()
                .allSatisfy(warning -> assertThat(warning).startsWith("299 - \""))
                .anySatisfy(warning -> assertThat(warning).contains("clamped"));
        assertThat(traceIds(mapper.readTree(response.getBody())))
                .containsExactlyInAnyOrder(login.t1().toHex(), login.t2().toHex());
    }

    @Test
    @DisplayName("диапазон целиком раньше окна хранения даёт пустую страницу с предупреждением, а не ошибку")
    void given_rangeBeforeWindow_when_searched_then_emptyPageWithWarning() {
        ResponseEntity<String> response = get("/api/v2/traces?attr." + IdpScenario.SESSION_KEY + "=whatever"
                + "&from=2020-01-01T00:00:00Z&to=2020-01-01T00:30:00Z");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().get("Warning")).isNotNull();
        JsonNode page = mapper.readTree(response.getBody());
        assertThat(page.get("traces").size()).isZero();
        assertThat(page.get("nextCursor").isNull()).isTrue();
    }

    @Test
    @DisplayName("размер страницы сверх максимума обрезается с предупреждением")
    void given_hugeLimit_when_searched_then_clampedWithWarning() {
        ResponseEntity<String> response =
                get("/api/v2/traces?attr." + IdpScenario.SESSION_KEY + "=whatever&limit=1000");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().get("Warning"))
                .isNotNull()
                .anySatisfy(warning -> assertThat(warning).contains("limit clamped"));
    }

    @Test
    @DisplayName("ошибки параметров поиска возвращают свои коды")
    void given_badParams_when_searched_then_errorCodes() {
        assertProblem(get("/api/v2/traces"), HttpStatus.BAD_REQUEST, "NO_CRITERIA");
        assertProblem(
                get("/api/v2/traces?attr.a=1&attr.b=2&attr.c=3&attr.d=4&attr.e=5&attr.f=6&attr.g=7&attr.h=8&attr.i=9"),
                HttpStatus.BAD_REQUEST,
                "TOO_MANY_CRITERIA");
        assertProblem(
                get("/api/v2/traces?attr.a=1&from=2036-01-02T00:00:00Z&to=2036-01-01T00:00:00Z"),
                HttpStatus.BAD_REQUEST,
                "INVALID_TIME_RANGE");
        assertProblem(get("/api/v2/traces?attr.a=1&cursor=not-a-cursor"), HttpStatus.BAD_REQUEST, "INVALID_CURSOR");
    }

    private void assertProblem(ResponseEntity<String> response, HttpStatus status, String code) {
        assertThat(response.getStatusCode()).isEqualTo(status);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(mapper.readTree(response.getBody()).get("code").asString()).isEqualTo(code);
    }

    private JsonNode search(String query) {
        ResponseEntity<String> response = get("/api/v2/traces?" + query);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return mapper.readTree(response.getBody());
    }

    private ResponseEntity<String> get(String path) {
        return rest.exchange(path, HttpMethod.GET, HttpTestSupport.bearer(issuer.reader()), String.class);
    }

    private static List<String> traceIds(JsonNode page) {
        List<String> ids = new ArrayList<>();
        page.get("traces").forEach(trace -> ids.add(trace.get("traceId").asString()));
        return ids;
    }

    private TraceId seedMatch(String value, Instant start) {
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(3)), WIDTH);
        TraceId traceId = TestTraces.traceId();
        writer.write(IngestBatchBuilder.aBatch()
                .receivedAt(start.plus(Duration.ofMinutes(5)))
                .searchableKeys("tcs.test.search-key")
                .span(
                        aSpan().traceId(traceId)
                                .spanId(TestTraces.spanId().toHex())
                                .name("search-op")
                                .start(start)
                                .duration(Duration.ofMillis(5))
                                .attributes(attributes()
                                        .put("tcs.test.search-key", value)
                                        .build())
                                .build(),
                        "search-svc")
                .build());
        TestRoles.asQuery();
        return traceId;
    }
}
