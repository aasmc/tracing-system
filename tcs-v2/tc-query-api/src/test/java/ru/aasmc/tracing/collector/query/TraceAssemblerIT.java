package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue;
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
import ru.aasmc.tracing.testinfra.TestRoles;

@QueryApiIT(properties = "tcs.query.max-spans-per-trace=2")
class TraceAssemblerIT {

    private static final Duration WIDTH = Duration.ofMinutes(10);
    private static final Instant DAY = Instant.parse("2035-03-01T00:00:00Z");
    private static final Instant RECEIVED_AT = DAY.plus(Duration.ofMinutes(5));
    private static final String SCHEMA_URL = "https://opentelemetry.io/schemas/1.24.0";

    private final TraceAssembler assembler;
    private final SpanBatchWriter writer;
    private final PartitionRepository partitions;

    TraceAssemblerIT(TraceAssembler assembler, SpanBatchWriter writer, PartitionRepository partitions) {
        this.assembler = assembler;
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
    @DisplayName(
            "сохранённый трейс возвращается со сводкой, типизированными атрибутами, событиями, ссылками и ресурсами")
    void given_storedTrace_when_assembled_then_fullViewWithTypedContent() {
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(2)), WIDTH);
        TraceId traceId = TestTraces.traceId();
        TraceId linkedTraceId = TestTraces.traceId();
        String gateway = "idp-gateway-" + traceId.toHex().substring(0, 8);
        String authService = "idp-auth-" + traceId.toHex().substring(0, 8);
        Instant rootStart = DAY.plus(Duration.ofMinutes(1));
        Instant childStart = rootStart.plusSeconds(38);
        Span root = aSpan().traceId(traceId)
                .spanId("0a08000000000001")
                .name("POST /login/otp")
                .kind(SpanKind.SERVER)
                .start(rootStart)
                .duration(Duration.ofMillis(684))
                .attributes(attributes()
                        .put("http.request.method", "POST")
                        .put("http.response.status_code", 200L)
                        .put("session.active", new AttributeValue.BoolValue(true))
                        .put("http.duration_seconds", new AttributeValue.DoubleValue(0.684))
                        .put(
                                "http.request.headers",
                                new AttributeValue.ArrayValue(List.of(
                                        new AttributeValue.StringValue("accept"),
                                        new AttributeValue.StringValue("content-type"))))
                        .put(
                                "login.methods",
                                new AttributeValue.KeyValueListValue(attributes()
                                        .put("primary", "password")
                                        .put("retries", 2L)
                                        .build()))
                        .put("payload.digest", new AttributeValue.BytesValue(new byte[] {1, 2, 3}))
                        .put("unset.value", new AttributeValue.EmptyValue())
                        .put(
                                "mixed",
                                new AttributeValue.ArrayValue(List.of(
                                        new AttributeValue.IntValue(7),
                                        new AttributeValue.BoolValue(true),
                                        new AttributeValue.DoubleValue(0.5),
                                        new AttributeValue.ArrayValue(
                                                List.of(new AttributeValue.StringValue("nested"))),
                                        new AttributeValue.KeyValueListValue(
                                                attributes().put("k", "v").build()),
                                        new AttributeValue.BytesValue(new byte[] {(byte) 255}),
                                        new AttributeValue.EmptyValue())))
                        .build())
                .build();
        Span child = aSpan().traceId(traceId)
                .spanId("0a08000000000002")
                .parent(root.spanId())
                .name("SecondFactorService.verify")
                .kind(SpanKind.INTERNAL)
                .start(childStart)
                .duration(Duration.ofMillis(590))
                .error()
                .attributes(attributes()
                        .put("user_id", "u-42")
                        .put("auth.factor", "SMS")
                        .build())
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

        TraceView view = assembler.assemble(traceId);

        assertThat(view.traceId()).isEqualTo(traceId.toHex());
        assertThat(view.truncated()).isFalse();
        assertThat(view.summary())
                .isEqualTo(new TraceSummaryView(
                        traceId.toHex(),
                        gateway,
                        "POST /login/otp",
                        true,
                        rootStart,
                        Duration.ofMillis(38_590),
                        2,
                        1,
                        List.of(authService, gateway).stream().sorted().toList(),
                        false,
                        null,
                        List.of()));
        assertThat(view.spans())
                .extracting(SpanView::name)
                .containsExactly("POST /login/otp", "SecondFactorService.verify");

        SpanView rootView = view.spans().getFirst();
        assertThat(rootView.spanId()).isEqualTo("0a08000000000001");
        assertThat(rootView.parentSpanId()).isNull();
        assertThat(rootView.kind()).isEqualTo("SERVER");
        assertThat(rootView.serviceName()).isEqualTo(gateway);
        assertThat(rootView.start()).isEqualTo(rootStart);
        assertThat(rootView.durationNanos()).isEqualTo(684_000_000L);
        assertThat(rootView.statusCode()).isEqualTo("UNSET");
        assertThat(rootView.statusMessage()).isNull();
        assertThat(rootView.receivedAt()).isEqualTo(RECEIVED_AT);
        assertThat(rootView.scope()).isEqualTo(new ScopeView("", null));
        assertThat(rootView.resource()).isEqualTo(TestTraces.hashHex(IngestBatchBuilder.resourceHashOf(gateway, null)));
        assertThat(rootView.attributes())
                .containsExactlyInAnyOrder(
                        new AttributeView("http.request.method", "string", "POST"),
                        new AttributeView("http.response.status_code", "int", "200"),
                        new AttributeView("session.active", "bool", true),
                        new AttributeView("http.duration_seconds", "double", 0.684),
                        new AttributeView("http.request.headers", "array", List.of("accept", "content-type")),
                        new AttributeView("login.methods", "kvlist", Map.of("primary", "password", "retries", "2")),
                        new AttributeView("payload.digest", "bytes", "AQID"),
                        new AttributeView("unset.value", "empty", null),
                        // список с null-элементом, поэтому Arrays.asList, а не List.of
                        new AttributeView(
                                "mixed",
                                "array",
                                Arrays.asList("7", true, 0.5, List.of("nested"), Map.of("k", "v"), "/w==", null)));
        assertThat(rootView.events()).isEmpty();
        assertThat(rootView.links()).isEmpty();

        SpanView childView = view.spans().get(1);
        assertThat(childView.parentSpanId()).isEqualTo("0a08000000000001");
        assertThat(childView.kind()).isEqualTo("INTERNAL");
        assertThat(childView.statusCode()).isEqualTo("ERROR");
        assertThat(childView.statusMessage()).isEqualTo("failed");
        assertThat(childView.resource())
                .isEqualTo(TestTraces.hashHex(IngestBatchBuilder.resourceHashOf(authService, SCHEMA_URL)));
        assertThat(childView.events())
                .containsExactly(new EventView(
                        "exception",
                        childStart.plusMillis(400),
                        List.of(new AttributeView("exception.type", "string", "java.lang.IllegalStateException"))));
        assertThat(childView.links()).singleElement().satisfies(link -> {
            assertThat(link.traceId()).isEqualTo(linkedTraceId.toHex());
            assertThat(link.traceState()).isEqualTo("congo=t61rcWkgMzE");
            assertThat(link.attributes()).containsExactly(new AttributeView("link.reason", "string", "retry"));
        });

        assertThat(view.resources())
                .containsOnlyKeys(
                        TestTraces.hashHex(IngestBatchBuilder.resourceHashOf(gateway, null)),
                        TestTraces.hashHex(IngestBatchBuilder.resourceHashOf(authService, SCHEMA_URL)));
        ResourceView authResource =
                view.resources().get(TestTraces.hashHex(IngestBatchBuilder.resourceHashOf(authService, SCHEMA_URL)));
        assertThat(authResource.schemaUrl()).isEqualTo(SCHEMA_URL);
        assertThat(authResource.attributes())
                .containsExactlyInAnyOrder(
                        new AttributeView("service.name", "string", authService),
                        new AttributeView("host.name", "string", "h1"));
        ResourceView gatewayResource =
                view.resources().get(TestTraces.hashHex(IngestBatchBuilder.resourceHashOf(gateway, null)));
        assertThat(gatewayResource.schemaUrl()).isNull();
        assertThat(gatewayResource.attributes()).containsExactly(new AttributeView("service.name", "string", gateway));
    }

    @Test
    @DisplayName("неизвестный идентификатор трейса сообщается как «не найден»")
    void given_unknownTraceId_when_assembled_then_traceNotFound() {
        assertThatThrownBy(() -> assembler.assemble(TestTraces.traceId()))
                .isInstanceOfSatisfying(
                        QueryViolationException.class,
                        exception -> assertThat(exception.code()).isEqualTo(QueryErrorCode.TRACE_NOT_FOUND));
    }

    @Test
    @DisplayName("kvlist с единственным ключом $bytes или $kvlist остаётся kvlist, а не байтами и не развёрткой")
    void given_kvlistWithTagLikeKeys_when_assembled_then_staysKvlist() {
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(2)), WIDTH);
        TraceId traceId = TestTraces.traceId();
        writer.write(IngestBatchBuilder.aBatch()
                .receivedAt(RECEIVED_AT)
                .span(
                        aSpan().traceId(traceId)
                                .spanId("0a08eeee00000001")
                                .name("op")
                                .start(DAY.plusSeconds(10))
                                .attributes(attributes()
                                        .put(
                                                "sole.bytes",
                                                new AttributeValue.KeyValueListValue(attributes()
                                                        .put("$bytes", "not-bytes")
                                                        .build()))
                                        .put(
                                                "sole.kvlist",
                                                new AttributeValue.KeyValueListValue(attributes()
                                                        .put("$kvlist", "not-a-wrapper")
                                                        .build()))
                                        .build())
                                .build(),
                        "tag-svc")
                .build());
        TestRoles.asQuery();

        TraceView view = assembler.assemble(traceId);

        assertThat(view.spans().getFirst().attributes())
                .containsExactlyInAnyOrder(
                        new AttributeView("sole.bytes", "kvlist", Map.of("$bytes", "not-bytes")),
                        new AttributeView("sole.kvlist", "kvlist", Map.of("$kvlist", "not-a-wrapper")));
    }

    @Test
    @DisplayName("трейс со спанами сверх настроенного лимита возвращает самые ранние спаны с признаком обрезки")
    void given_traceOverSpanLimit_when_assembled_then_earliestSpansAndTruncated() {
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(2)), WIDTH);
        TraceId traceId = TestTraces.traceId();
        IngestBatchBuilder batch = IngestBatchBuilder.aBatch().receivedAt(RECEIVED_AT);
        for (int i = 0; i < 3; i++) {
            batch.span(
                    aSpan().traceId(traceId)
                            .spanId("0a08ffff0000000" + i)
                            .name("span-" + i)
                            .start(DAY.plusSeconds(10L * i))
                            .build(),
                    "bulk-service");
        }
        writer.write(batch.build());
        TestRoles.asQuery();

        TraceView view = assembler.assemble(traceId);

        assertThat(view.truncated()).isTrue();
        assertThat(view.spans()).extracting(SpanView::name).containsExactly("span-0", "span-1");
    }
}
