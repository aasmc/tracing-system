package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRetention;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.ImportantRuleRepository;
import ru.aasmc.tracing.collector.persistence.ImportantTraceCopy;
import ru.aasmc.tracing.collector.persistence.ImportantTraceWriter;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TestJwtIssuer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@QueryApiIT(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
class ImportantTraceControllerIT {

    private static final Instant DAY = Instant.parse("2035-11-01T00:00:00Z");
    private static final Instant RECEIVED = DAY.plus(Duration.ofMinutes(5));
    private static final Instant NOW = DAY.plus(Duration.ofHours(2));
    private static final Instant EXPIRES = NOW.plus(Duration.ofDays(1));

    private final TestRestTemplate rest;
    private final TestJwtIssuer issuer;
    private final ObjectMapper mapper;
    private final SpanBatchWriter spans;
    private final ImportantTraceWriter importantWriter;
    private final OpenSearchOrdinaryFixture ordinary;
    private final ImportantRuleRepository ruleRepository;
    private final MutableClock clock;
    private final List<TraceId> seeded = new ArrayList<>();
    private final List<UUID> rules = new ArrayList<>();
    private final Map<TraceId, String> spanIds = new HashMap<>();

    ImportantTraceControllerIT(
            TestRestTemplate rest,
            TestJwtIssuer issuer,
            ObjectMapper mapper,
            SpanBatchWriter spans,
            ImportantTraceWriter importantWriter,
            OpenSearchOrdinaryFixture ordinary,
            ImportantRuleRepository ruleRepository,
            MutableClock clock) {
        this.rest = rest;
        this.issuer = issuer;
        this.mapper = mapper;
        this.spans = spans;
        this.importantWriter = importantWriter;
        this.ordinary = ordinary;
        this.ruleRepository = ruleRepository;
        this.clock = clock;
    }

    @BeforeEach
    void setUp() {
        clock.setInstant(NOW);
    }

    @AfterEach
    void cleanUp() {
        rules.forEach(ruleId -> ruleRepository.delete(ruleId, 1));
        if (!seeded.isEmpty()) {
            List<UUID> ids = seeded.stream().map(TraceId::toUuid).toList();
        }
        importantWriter.deleteOrphanedResources(100);
        clock.reset();
    }

    @Test
    @DisplayName("первый час не удваивает трейс, а удалённое правило оставляет snapshot в trace и span ответах")
    void firstHourAndDeletedRuleSnapshot() {
        TraceId traceId = TestTraces.traceId();
        UUID ruleId = UUID.randomUUID();
        seedSuccessful(traceId, ruleId, "Deleted historical rule", EXPIRES);
        dropOrdinaryRule(ruleId);

        JsonNode trace = okJson("/api/v2/traces/" + traceId.toHex());
        JsonNode summary = trace.get("summary");
        assertThat(summary.get("spanCount").asInt()).isEqualTo(1);
        assertThat(summary.get("important").asBoolean()).isTrue();
        assertThat(summary.get("expiresAt").asString()).isEqualTo(EXPIRES.toString());
        assertThat(summary.get("matchedRules").get(0).get("ruleId").asString()).isEqualTo(ruleId.toString());
        assertThat(summary.get("matchedRules").get(0).get("ruleName").asString())
                .isEqualTo("Deleted historical rule");

        JsonNode span = okJson("/api/v2/spans/" + spanIds.get(traceId));
        assertThat(span.get("matches")).hasSize(1);
        JsonNode match = span.get("matches").get(0);
        assertThat(match.get("important").asBoolean()).isTrue();
        assertThat(match.get("matchedRules").get(0).get("ruleName").asString()).isEqualTo("Deleted historical rule");
    }

    @Test
    @DisplayName("после ordinary expiry важные trace/span/resource доступны, а ordinary и истёкший important дают 404")
    void postExpiryRouting() {
        TraceId important = TestTraces.traceId();
        seedSuccessful(important, UUID.randomUUID(), "Important", EXPIRES);
        dropOrdinary(important);

        JsonNode trace = okJson("/api/v2/traces/" + important.toHex());
        assertThat(trace.get("summary").get("important").asBoolean()).isTrue();
        assertThat(trace.get("resources").toString()).contains("important-resource");
        assertThat(okJson("/api/v2/spans/" + spanIds.get(important)).get("matches"))
                .hasSize(1);
        JsonNode foundByAttribute = okJson("/api/v2/important-traces?attr.client_id=shared");
        assertThat(foundByAttribute.get("traces").get(0).get("traceId").asString())
                .isEqualTo(important.toHex());

        TraceId ordinary = TestTraces.traceId();
        seedOrdinary(ordinary);
        dropOrdinary(ordinary);
        assertThat(get("/api/v2/traces/" + ordinary.toHex(), issuer.reader()).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);

        TraceId expired = TestTraces.traceId();
        seedSuccessful(expired, UUID.randomUUID(), "Expired", NOW.minusSeconds(1));
        dropOrdinary(expired);
        assertThat(get("/api/v2/traces/" + expired.toHex(), issuer.reader()).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        ResponseEntity<String> expiredSpan = get("/api/v2/spans/" + spanIds.get(expired), issuer.reader());
        assertThat(expiredSpan.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(expiredSpan.getBody()).get("matches")).isEmpty();
    }

    @Test
    @DisplayName("important search выполняет AND, keyset и errorsOnly без ordinary retention clamp")
    void importantSearchFiltersAndKeyset() {
        TraceId first = TestTraces.traceId();
        TraceId second = TestTraces.traceId();
        TraceId third = TestTraces.traceId();
        UUID ruleId = UUID.randomUUID();
        seedSuccessful(first, ruleId, "Rule", EXPIRES);
        seedError(second, ruleId, "Rule", EXPIRES);
        seedSuccessful(third, UUID.randomUUID(), "Other", EXPIRES);
        List<String> expected = List.of(first, second, third).stream()
                .sorted()
                .map(TraceId::toHex)
                .toList()
                .reversed();

        JsonNode page1 = okJson("/api/v2/important-traces?attr.client_id=shared&attr.env=prod&limit=1");
        assertThat(page1.get("traces").get(0).get("traceId").asString()).isEqualTo(expected.get(0));
        String cursor = page1.get("nextCursor").asString();
        JsonNode page2 =
                okJson("/api/v2/important-traces?attr.client_id=shared&attr.env=prod&limit=1&cursor=" + cursor);
        assertThat(page2.get("traces").get(0).get("traceId").asString()).isEqualTo(expected.get(1));
        assertThat(page1.get("traces").get(0).get("important").asBoolean()).isTrue();

        JsonNode errors = okJson("/api/v2/important-traces?errorsOnly=true&ruleId=" + ruleId);
        assertThat(errors.get("traces")).hasSize(1);
        assertThat(errors.get("traces").get(0).get("traceId").asString()).isEqualTo(second.toHex());
        assertThat(errors.get("traces").get(0).get("errorCount").asInt()).isEqualTo(1);
    }

    @Test
    @DisplayName("stats ограничивает окно, считает ошибки и возвращает нулевую долю без NaN")
    void importantStatsWindowsAndErrors() {
        seedSuccessful(TestTraces.traceId(), UUID.randomUUID(), "Success", EXPIRES);
        seedError(TestTraces.traceId(), UUID.randomUUID(), "Error", EXPIRES);

        JsonNode stats = okJson("/api/v2/important-traces/stats?window=PT24H");
        assertThat(stats.get("total").asLong()).isEqualTo(2);
        assertThat(stats.get("errors").asLong()).isEqualTo(1);
        assertThat(stats.get("errorRate").asDouble()).isEqualTo(0.5);
        assertThat(stats.get("from").asString())
                .isEqualTo(NOW.minus(Duration.ofHours(24)).toString());
        assertThat(stats.get("to").asString()).isEqualTo(NOW.toString());
        assertThat(stats.get("dataAsOf").asString()).isEqualTo(NOW.toString());

        JsonNode zero = okJson("/api/v2/important-traces/stats?ruleId=" + UUID.randomUUID());
        assertThat(zero.get("total").asLong()).isZero();
        assertThat(zero.get("errorRate").asDouble()).isZero();
        assertProblem("/api/v2/important-traces/stats?window=PT0S", "INVALID_ANALYTICS_WINDOW");
        assertProblem("/api/v2/important-traces/stats?window=bad", "INVALID_ANALYTICS_WINDOW");
        assertProblem("/api/v2/important-traces/stats?window=PT169H", "ANALYTICS_WINDOW_TOO_LARGE");
        assertProblem("/api/v2/important-traces?cursor=bad", "INVALID_CURSOR");
        assertProblem("/api/v2/important-traces?from=" + NOW + "&to=" + NOW, "INVALID_TIME_RANGE");
    }

    private void seedSuccessful(TraceId traceId, UUID ruleId, String ruleName, Instant expiresAt) {
        String spanId = TestTraces.spanId().toHex();
        spanIds.put(traceId, spanId);
        seedSpan(
                traceId,
                ruleId,
                ruleName,
                expiresAt,
                importantSpan(traceId, spanId).build());
    }

    private void seedError(TraceId traceId, UUID ruleId, String ruleName, Instant expiresAt) {
        String spanId = TestTraces.spanId().toHex();
        spanIds.put(traceId, spanId);
        seedSpan(
                traceId,
                ruleId,
                ruleName,
                expiresAt,
                importantSpan(traceId, spanId).error().build());
    }

    private void seedSpan(TraceId traceId, UUID ruleId, String ruleName, Instant expiresAt, Span span) {
        seeded.add(traceId);
        if (!rules.contains(ruleId)) {
            rules.add(ruleId);
            ruleRepository.insert(new ImportantTraceRule(
                    ruleId,
                    ruleName,
                    new ImportantTraceRetention(Duration.ofDays(1)),
                    true,
                    1,
                    NOW,
                    NOW,
                    List.of(new KeyValue("client_id", "shared"))));
        }
        spans.write(IngestBatchBuilder.aBatch()
                .receivedAt(RECEIVED)
                .searchableKeys("client_id", "env")
                .span(span, "important-resource")
                .build());
        importantWriter.copyImportant(
                List.of(new ImportantTraceCopy(
                        traceId.toUuid(),
                        RECEIVED,
                        RECEIVED,
                        span.status().code() == ru.aasmc.tracing.collector.domain.trace.StatusCode.ERROR,
                        List.of(new ImportantTraceCopy.RuleMatch(ruleId, ruleName, expiresAt)))),
                NOW);
        ordinary.refreshImportant();
    }

    private void seedOrdinary(TraceId traceId) {
        seeded.add(traceId);
        spans.write(IngestBatchBuilder.aBatch()
                .receivedAt(RECEIVED)
                .span(
                        aSpan().traceId(traceId)
                                .spanId(TestTraces.spanId().toHex())
                                .start(DAY.plus(Duration.ofMinutes(1)))
                                .build(),
                        "ordinary-resource")
                .build());
    }

    private void dropOrdinary(TraceId traceId) {
        ordinary.delete(traceId);
    }

    private void dropOrdinaryRule(UUID ruleId) {
        ruleRepository.delete(ruleId, 1);
    }

    private static SpanBuilder importantSpan(TraceId traceId, String spanId) {
        return aSpan().traceId(traceId)
                .spanId(spanId)
                .name("important-op")
                .start(DAY.plus(Duration.ofMinutes(1)))
                .attributes(attributes()
                        .put("client_id", "shared")
                        .put("env", "prod")
                        .build());
    }

    private JsonNode okJson(String path) {
        ResponseEntity<String> response = get(path, issuer.reader());
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return mapper.readTree(response.getBody());
    }

    private void assertProblem(String path, String code) {
        ResponseEntity<String> response = get(path, issuer.reader());
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(mapper.readTree(response.getBody()).get("code").asString()).isEqualTo(code);
    }

    /** {@code null} token означает anonymous запрос. */
    private ResponseEntity<String> get(String path, @Nullable String token) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
    }
}
