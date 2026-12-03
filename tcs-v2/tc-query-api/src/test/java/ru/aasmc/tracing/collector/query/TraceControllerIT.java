package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.domain.trace.SpanEvent;
import ru.aasmc.tracing.collector.domain.trace.SpanKind;
import ru.aasmc.tracing.collector.domain.trace.SpanLink;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.collector.testmodel.domain.TestTime;
import ru.aasmc.tracing.testinfra.TestJwtIssuer;
import ru.aasmc.tracing.testinfra.TestRoles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Чтение трейса по HTTP. Проверяет полную форму JSON (сводка, типизированные атрибуты, события, ссылки,
 * ресурсы, обрезка) и коды ошибок идентификатора.
 */
@QueryApiIT(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "tcs.query.max-spans-per-trace=2")
@AutoConfigureTestRestTemplate
class TraceControllerIT {

    private static final Duration WIDTH = Duration.ofMinutes(10);
    private static final Instant DAY = Instant.parse("2036-02-01T00:00:00Z");
    private static final Instant RECEIVED_AT = DAY.plus(Duration.ofMinutes(5));
    private static final String SCHEMA_URL = "https://opentelemetry.io/schemas/1.24.0";

    private final TestRestTemplate rest;
    private final TestJwtIssuer issuer;
    private final ObjectMapper mapper;
    private final SpanBatchWriter writer;
    private final PartitionRepository partitions;

    TraceControllerIT(
            TestRestTemplate rest,
            TestJwtIssuer issuer,
            ObjectMapper mapper,
            SpanBatchWriter writer,
            PartitionRepository partitions) {
        this.rest = rest;
        this.issuer = issuer;
        this.mapper = mapper;
        this.writer = writer;
        this.partitions = partitions;
    }

    @Test
    @DisplayName("сохранённый трейс возвращается полной формой JSON по образцу контракта")
    void given_storedTrace_when_fetched_then_fullJsonShape() {
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(2)), WIDTH);
        TraceId traceId = TestTraces.traceId();
        TraceId linkedTraceId = TestTraces.traceId();
        String gateway = "idp-gateway-" + traceId.toHex().substring(0, 8);
        String authService = "idp-auth-" + traceId.toHex().substring(0, 8);
        Instant rootStart = DAY.plus(Duration.ofMinutes(1));
        Instant childStart = rootStart.plusSeconds(38);
        Span root = aSpan().traceId(traceId)
                .spanId("0b01000000000001")
                .name("POST /login/otp")
                .kind(SpanKind.SERVER)
                .start(rootStart)
                .duration(Duration.ofMillis(684))
                .attributes(attributes()
                        .put("http.request.method", "POST")
                        .put("http.response.status_code", 200L)
                        .build())
                .build();
        Span child = aSpan().traceId(traceId)
                .spanId("0b01000000000002")
                .parent(root.spanId())
                .name("SecondFactorService.verify")
                .kind(SpanKind.INTERNAL)
                .start(childStart)
                .duration(Duration.ofMillis(590))
                .error()
                .attributes(attributes().put("auth.factor", "SMS").build())
                .events(List.of(new SpanEvent(
                        "exception",
                        TestTime.at(childStart.plusMillis(400)),
                        attributes()
                                .put("exception.type", "java.lang.IllegalStateException")
                                .build(),
                        0)))
                .links(List.of(new SpanLink(
                        linkedTraceId,
                        TestTraces.spanId(),
                        "congo=t61rcWkgMzE",
                        attributes().put("link.reason", "retry").build(),
                        0)))
                .build();
        writer.write(IngestBatchBuilder.aBatch()
                .receivedAt(RECEIVED_AT)
                .resource(authService, "{\"service.name\":\"" + authService + "\",\"host.name\":\"h1\"}", SCHEMA_URL)
                .span(root, gateway)
                .span(child, authService)
                .build());
        TestRoles.asQuery();

        ResponseEntity<String> response = rest.exchange(
                "/api/v2/traces/" + traceId.toHex(),
                HttpMethod.GET,
                HttpTestSupport.bearer(issuer.reader()),
                String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        JsonNode view = mapper.readTree(response.getBody());
        assertThat(view.get("traceId").asString()).isEqualTo(traceId.toHex());
        assertThat(view.get("truncated").asBoolean()).isFalse();

        JsonNode summary = view.get("summary");
        assertThat(summary.get("rootServiceName").asString()).isEqualTo(gateway);
        assertThat(summary.get("rootSpanName").asString()).isEqualTo("POST /login/otp");
        assertThat(summary.get("rootSpanFound").asBoolean()).isTrue();
        assertThat(summary.get("start").asString()).isEqualTo(rootStart.toString());
        assertThat(summary.get("duration").asString())
                .isEqualTo(Duration.ofMillis(38_590).toString());
        assertThat(summary.get("spanCount").asInt()).isEqualTo(2);
        assertThat(summary.get("errorCount").asInt()).isEqualTo(1);

        JsonNode spans = view.get("spans");
        assertThat(spans.size()).isEqualTo(2);
        JsonNode rootView = spans.get(0);
        assertThat(rootView.get("spanId").asString()).isEqualTo("0b01000000000001");
        assertThat(rootView.get("parentSpanId").isNull()).isTrue();
        assertThat(rootView.get("kind").asString()).isEqualTo("SERVER");
        assertThat(rootView.get("statusCode").asString()).isEqualTo("UNSET");
        assertThat(rootView.get("receivedAt").asString()).isEqualTo(RECEIVED_AT.toString());
        assertThat(rootView.get("attributes")).anySatisfy(attribute -> {
            assertThat(attribute.get("key").asString()).isEqualTo("http.response.status_code");
            assertThat(attribute.get("type").asString()).isEqualTo("int");
            // 64-битные целые уходят строками, чтобы JavaScript не терял точность
            assertThat(attribute.get("value").asString()).isEqualTo("200");
        });

        JsonNode childView = spans.get(1);
        assertThat(childView.get("parentSpanId").asString()).isEqualTo("0b01000000000001");
        assertThat(childView.get("statusCode").asString()).isEqualTo("ERROR");
        JsonNode event = childView.get("events").get(0);
        assertThat(event.get("name").asString()).isEqualTo("exception");
        assertThat(event.get("time").asString())
                .isEqualTo(childStart.plusMillis(400).toString());
        JsonNode link = childView.get("links").get(0);
        assertThat(link.get("traceId").asString()).isEqualTo(linkedTraceId.toHex());
        assertThat(link.get("traceState").asString()).isEqualTo("congo=t61rcWkgMzE");

        JsonNode resources = view.get("resources");
        long authHash = IngestBatchBuilder.resourceHashOf(authService, SCHEMA_URL);
        String authHashHex = TestTraces.hashHex(authHash);
        assertThat(resources.has(authHashHex)).isTrue();
        assertThat(resources.get(authHashHex).get("schemaUrl").asString()).isEqualTo(SCHEMA_URL);
        assertThat(resources.get(authHashHex).get("attributes")).anySatisfy(attribute -> {
            assertThat(attribute.get("key").asString()).isEqualTo("host.name");
            assertThat(attribute.get("value").asString()).isEqualTo("h1");
        });
    }

    @Test
    @DisplayName("трейс со спанами сверх лимита возвращает обрезанное представление")
    void given_traceOverSpanLimit_when_fetched_then_truncatedView() {
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(2)), WIDTH);
        TraceId traceId = TestTraces.traceId();
        IngestBatchBuilder batch = IngestBatchBuilder.aBatch().receivedAt(RECEIVED_AT);
        for (int i = 0; i < 3; i++) {
            batch.span(
                    aSpan().traceId(traceId)
                            .spanId("0b01ffff0000000" + i)
                            .name("span-" + i)
                            .start(DAY.plusSeconds(10L * i))
                            .build(),
                    "bulk-service");
        }
        writer.write(batch.build());
        TestRoles.asQuery();

        ResponseEntity<String> response = rest.exchange(
                "/api/v2/traces/" + traceId.toHex(),
                HttpMethod.GET,
                HttpTestSupport.bearer(issuer.reader()),
                String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode view = mapper.readTree(response.getBody());
        assertThat(view.get("truncated").asBoolean()).isTrue();
        assertThat(view.get("spans").size()).isEqualTo(2);
        assertThat(view.get("spans").get(0).get("name").asString()).isEqualTo("span-0");
        assertThat(view.get("spans").get(1).get("name").asString()).isEqualTo("span-1");
    }

    @Test
    @DisplayName("неразбираемый идентификатор трейса даёт 400 INVALID_TRACE_ID")
    void given_badTraceId_when_fetched_then_invalidTraceId() {
        ResponseEntity<String> response = rest.exchange(
                "/api/v2/traces/not-a-trace", HttpMethod.GET, HttpTestSupport.bearer(issuer.reader()), String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(mapper.readTree(response.getBody()).get("code").asString()).isEqualTo("INVALID_TRACE_ID");
    }

    @Test
    @DisplayName("неизвестный трейс даёт 404 TRACE_NOT_FOUND")
    void given_unknownTrace_when_fetched_then_notFound() {
        ResponseEntity<String> response = rest.exchange(
                "/api/v2/traces/" + TestTraces.traceId().toHex(),
                HttpMethod.GET,
                HttpTestSupport.bearer(issuer.reader()),
                String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(mapper.readTree(response.getBody()).get("code").asString()).isEqualTo("TRACE_NOT_FOUND");
    }
}
