package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsMetricType;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsWidget;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.AnalyticsWidgetRepository;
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

@QueryApiIT(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "tcs.analytics.default-window=1h",
            "tcs.analytics.max-window=1h",
            "tcs.business-operations.definitions[0].name=analytics.login",
            "tcs.business-operations.definitions[0].keys[0]=" + IdpScenario.SESSION_KEY,
            "tcs.business-operations.definitions[0].keys[1]=" + IdpScenario.CODE_KEY,
            "tcs.business-operations.definitions[1].name=analytics.client",
            "tcs.business-operations.definitions[1].keys[0]=client_id"
        })
@AutoConfigureTestRestTemplate
class AnalyticsControllerIT {

    private static final String PLAN = "analytics.plan";
    private static final String MARKER = "analytics.marker";

    private final TestRestTemplate rest;
    private final TestJwtIssuer issuer;
    private final ObjectMapper mapper;
    private final SpanBatchWriter writer;
    private final PartitionRepository partitions;
    private final AnalyticsWidgetRepository widgets;
    private final OperationProjector projector;
    private final MutableClock clock;
    private final NamedParameterJdbcTemplate jdbc;
    private final IdpLoginFixture fixture;
    private final List<UUID> widgetIds = new ArrayList<>();
    private final List<TraceId> traceIds = new ArrayList<>();

    AnalyticsControllerIT(
            TestRestTemplate rest,
            TestJwtIssuer issuer,
            ObjectMapper mapper,
            SpanBatchWriter writer,
            PartitionRepository partitions,
            AnalyticsWidgetRepository widgets,
            OperationProjector projector,
            MutableClock clock,
            NamedParameterJdbcTemplate jdbc) {
        this.rest = rest;
        this.issuer = issuer;
        this.mapper = mapper;
        this.writer = writer;
        this.partitions = partitions;
        this.widgets = widgets;
        this.projector = projector;
        this.clock = clock;
        this.jdbc = jdbc;
        this.fixture = new IdpLoginFixture(writer, partitions);
    }

    @AfterEach
    void cleanUp() {
        TestRoles.clear();
        if (!widgetIds.isEmpty()) {
            jdbc.update("DELETE FROM tc.analytics_widget WHERE id IN (:ids)", Map.of("ids", widgetIds));
        }
        jdbc.update(
                "DELETE FROM tc.operation_instance WHERE definition_name IN ('analytics.login', 'analytics.client')",
                Map.of());
        if (!traceIds.isEmpty()) {
            List<UUID> ids = traceIds.stream().map(TraceId::toUuid).toList();
            jdbc.update("DELETE FROM tc.operation_work_request WHERE trace_id IN (:ids)", Map.of("ids", ids));
            jdbc.update("DELETE FROM tc.trace_attribute WHERE trace_id IN (:ids)", Map.of("ids", ids));
            jdbc.update("DELETE FROM tc.span WHERE trace_id IN (:ids)", Map.of("ids", ids));
        }
        clock.reset();
    }

    @Test
    @DisplayName("дашборд возвращает scalar/group traces и operations с AND, ошибками и multi-values без дублей")
    void scalarAndGroupedAnalytics() {
        Instant day = Instant.parse("2037-03-01T00:00:00Z");
        IdpLoginFixture.Login login = fixture.seed(day);
        traceIds.addAll(List.of(login.t1(), login.t2(), login.t3()));
        TraceId standalone = TestTraces.traceId();
        traceIds.add(standalone);
        String standaloneSession = TestIds.name("standalone");
        write(
                day,
                List.of(
                        span(
                                login.t1(),
                                day.plusSeconds(50),
                                attributes()
                                        .put(IdpScenario.SESSION_KEY, login.session())
                                        .put(PLAN, "alpha")
                                        .build()),
                        span(
                                login.t1(),
                                day.plusSeconds(51),
                                attributes().put(PLAN, "beta").build()),
                        span(
                                login.t2(),
                                day.plusSeconds(52),
                                attributes().put(PLAN, "beta").build()),
                        span(
                                login.t2(),
                                day.plusSeconds(53),
                                attributes().put(PLAN, "gamma").build()),
                        span(
                                login.t3(),
                                day.plusSeconds(54),
                                attributes().put(PLAN, "gamma").build()),
                        span(
                                standalone,
                                day.plusSeconds(55),
                                attributes()
                                        .put(IdpScenario.SESSION_KEY, standaloneSession)
                                        .put("client_id", "analytics-standalone")
                                        .put(PLAN, "alpha")
                                        .build())));
        projector.runOnce();

        widget("all-traces", AnalyticsMetricType.TRACES, null, null, List.of(), true, 0);
        widget(
                "and-traces",
                AnalyticsMetricType.TRACES,
                null,
                null,
                List.of(
                        new KeyValue(IdpScenario.SESSION_KEY, login.session()),
                        new KeyValue(IdpScenario.CODE_KEY, login.code())),
                true,
                1);
        widget("trace-groups", AnalyticsMetricType.TRACES, null, PLAN, List.of(), true, 2);
        widget("login-operations", AnalyticsMetricType.OPERATIONS, "analytics.login", null, List.of(), true, 3);
        widget("operation-groups", AnalyticsMetricType.OPERATIONS, "analytics.login", PLAN, List.of(), true, 4);
        widget(
                "and-operation",
                AnalyticsMetricType.OPERATIONS,
                "analytics.login",
                null,
                List.of(
                        new KeyValue(IdpScenario.SESSION_KEY, login.session()),
                        new KeyValue(IdpScenario.CODE_KEY, login.code())),
                true,
                5);
        widget("disabled", AnalyticsMetricType.TRACES, null, null, List.of(), false, 6);

        JsonNode response = okJson("/api/v2/analytics?window=PT1H");
        assertThat(response.get("results")).hasSize(6);
        assertThat(response.get("window").asString()).isEqualTo("PT1H");
        assertThat(response.get("from").asString()).isEqualTo(day.toString());
        assertThat(response.get("to").asString())
                .isEqualTo(day.plus(Duration.ofHours(1)).toString());
        assertThat(response.get("dataAsOf").asString())
                .isEqualTo(response.get("to").asString());
        assertThat(response.get("warnings")).isEmpty();
        assertScalar(result(response, "all-traces"), "traceCount", 4, 1);
        assertScalar(result(response, "and-traces"), "traceCount", 1, 1);
        assertScalar(result(response, "login-operations"), "operationCount", 2, 1);
        assertScalar(result(response, "and-operation"), "operationCount", 1, 1);
        assertGroups(result(response, "trace-groups"), List.of("alpha:2:0", "beta:2:1", "gamma:2:1"));
        assertGroups(result(response, "operation-groups"), List.of("alpha:2:1", "beta:1:1", "gamma:1:1"));
        assertThat(result(response, "trace-groups").get("traceCount").isNull()).isTrue();
        assertThat(result(response, "trace-groups").get("groupsTruncated").asBoolean())
                .isFalse();

        assertThat(okValues("/api/v2/analytics/attribute-values?key=" + PLAN + "&limit=2"))
                .containsExactly("alpha", "beta");
        assertThat(okValues("/api/v2/analytics/attribute-values?key=" + PLAN + "&prefix=beta"))
                .containsExactly("beta");
        assertProblem("/api/v2/analytics/attribute-values?key=unknown.key", "UNKNOWN_ATTRIBUTE_KEY");
        assertProblem("/api/v2/analytics/attribute-values?key=" + PLAN + "&limit=0", "INVALID_REQUEST_PARAMETER");
        assertProblem("/api/v2/analytics/attribute-values?key=" + PLAN + "&limit=101", "INVALID_REQUEST_PARAMETER");
    }

    @Test
    @DisplayName("группировка ограничена двадцатью значениями и сообщает truncation на настоящих строках")
    void groupedAnalyticsAreTruncated() {
        Instant day = Instant.parse("2037-03-02T00:00:00Z");
        List<ru.aasmc.tracing.collector.domain.trace.Span> spans = new ArrayList<>();
        for (int index = 0; index < 21; index++) {
            TraceId traceId = TestTraces.traceId();
            traceIds.add(traceId);
            spans.add(span(
                    traceId,
                    day.plusSeconds(index),
                    attributes()
                            .put(MARKER, "truncate")
                            .put(PLAN, "t%02d".formatted(index))
                            .build()));
        }
        write(day, spans);
        widget("truncated", AnalyticsMetricType.TRACES, null, PLAN, List.of(new KeyValue(MARKER, "truncate")), true, 0);

        JsonNode result = result(okJson("/api/v2/analytics"), "truncated");
        assertThat(result.get("groups")).hasSize(20);
        assertThat(result.get("groupsTruncated").asBoolean()).isTrue();
        assertThat(result.get("groups").get(0).get("value").asString()).isEqualTo("t00");
        assertThat(result.get("groups")
                        .get(result.get("groups").size() - 1)
                        .get("value")
                        .asString())
                .isEqualTo("t19");
    }

    @Test
    @DisplayName("окна принимают 1m и ровно max, а max+1s, malformed и неположительные получают стабильные 400")
    void windowValidationAndZeroRows() {
        Instant day = Instant.parse("2037-03-03T00:00:00Z");
        TraceId traceId = TestTraces.traceId();
        traceIds.add(traceId);
        write(day, List.of(span(traceId, day, attributes().build())));
        widget("all", AnalyticsMetricType.TRACES, null, null, List.of(), true, 0);

        assertScalar(result(okJson("/api/v2/analytics"), "all"), "traceCount", 1, 0);
        assertScalar(result(okJson("/api/v2/analytics?window=PT1H"), "all"), "traceCount", 1, 0);
        assertScalar(result(okJson("/api/v2/analytics?window=PT1M"), "all"), "traceCount", 0, 0);
        assertWindowProblem("PT1H1S", "ANALYTICS_WINDOW_TOO_LARGE");
        assertWindowProblem("not-a-duration", "INVALID_ANALYTICS_WINDOW");
        assertWindowProblem("PT0S", "INVALID_ANALYTICS_WINDOW");
        assertWindowProblem("-PT1S", "INVALID_ANALYTICS_WINDOW");

        widget("broken", AnalyticsMetricType.TRACES, null, "not.indexed", List.of(), true, 1);
        assertProblem("/api/v2/analytics", "UNKNOWN_ATTRIBUTE_KEY");
    }

    private void write(Instant day, List<ru.aasmc.tracing.collector.domain.trace.Span> spans) {
        clock.setInstant(day.plus(Duration.ofHours(1)));
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(day, day.plus(Duration.ofHours(3)), Duration.ofMinutes(10));
        var batch = IngestBatchBuilder.aBatch()
                .receivedAt(day.plus(Duration.ofMinutes(5)))
                .searchableKeys(IdpScenario.SESSION_KEY, IdpScenario.CODE_KEY, "client_id", "user_id", PLAN, MARKER);
        spans.forEach(span -> batch.span(span, "analytics-http-test"));
        writer.write(batch.build());
        TestRoles.asQuery();
    }

    private static ru.aasmc.tracing.collector.domain.trace.Span span(
            TraceId traceId, Instant start, ru.aasmc.tracing.collector.domain.attribute.Attributes attrs) {
        return aSpan().traceId(traceId)
                .spanId(TestTraces.spanId().toHex())
                .start(start)
                .attributes(attrs)
                .build();
    }

    private void widget(
            String name,
            AnalyticsMetricType type,
            @Nullable String definition,
            @Nullable String groupBy,
            List<KeyValue> criteria,
            boolean enabled,
            int position) {
        Instant now = clock.instant();
        AnalyticsWidget widget = new AnalyticsWidget(
                UUID.randomUUID(), name, type, definition, groupBy, position, enabled, 1, now, now, criteria);
        widgets.insert(widget);
        widgetIds.add(widget.id());
    }

    private JsonNode okJson(String path) {
        ResponseEntity<String> response = exchange(path);
        assertThat(response.getStatusCode()).as(response.getBody()).isEqualTo(HttpStatus.OK);
        return mapper.readTree(response.getBody());
    }

    private List<String> okValues(String path) {
        ResponseEntity<String> response = exchange(path);
        assertThat(response.getStatusCode()).as(response.getBody()).isEqualTo(HttpStatus.OK);
        return List.of(mapper.readValue(response.getBody(), String[].class));
    }

    private ResponseEntity<String> exchange(String path) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(issuer.reader());
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
    }

    private void assertWindowProblem(String window, String code) {
        assertProblem("/api/v2/analytics?window=" + window, code);
    }

    private void assertProblem(String path, String code) {
        ResponseEntity<String> response = exchange(path);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(mapper.readTree(response.getBody()).get("code").asString()).isEqualTo(code);
    }

    private static JsonNode result(JsonNode response, String name) {
        for (JsonNode result : response.get("results")) {
            if (name.equals(result.get("name").asString())) {
                return result;
            }
        }
        throw new AssertionError("no widget result named " + name);
    }

    private static void assertScalar(JsonNode result, String countField, long count, long errors) {
        assertThat(result.get(countField).asLong()).isEqualTo(count);
        assertThat(result.get("errorCount").asLong()).isEqualTo(errors);
        assertThat(result.get("groups")).isEmpty();
        assertThat(result.get("groupsTruncated").asBoolean()).isFalse();
    }

    private static void assertGroups(JsonNode result, List<String> expected) {
        List<String> actual = new ArrayList<>();
        result.get("groups")
                .forEach(group -> actual.add(
                        group.get("value").asString() + ":" + group.get("count").asLong() + ":"
                                + group.get("errorCount").asLong()));
        assertThat(actual).isEqualTo(expected);
    }
}
