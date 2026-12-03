package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.testinfra.TestJwtIssuer;
import ru.aasmc.tracing.testinfra.TestRoles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Поиск трейсов по идентификатору спана. Идентификаторы спанов 64-битные и могут повторяться в разных
 * трейсах, поэтому совпадений ноль, одно или несколько; ответ упорядочен по времени начала, новые первыми.
 */
@QueryApiIT(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
class SpanControllerIT {

    private static final Duration WIDTH = Duration.ofMinutes(10);
    private static final Instant DAY = Instant.parse("2036-03-01T00:00:00Z");

    private final TestRestTemplate rest;
    private final TestJwtIssuer issuer;
    private final ObjectMapper mapper;
    private final SpanBatchWriter writer;
    private final PartitionRepository partitions;

    SpanControllerIT(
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
    @DisplayName("одинаковый идентификатор спана в двух трейсах даёт два совпадения, новые первыми")
    void given_sharedSpanId_when_fetched_then_matchesNewestFirst() {
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(2)), WIDTH);
        SpanId sharedSpanId = TestTraces.spanId();
        TraceId olderTrace = TestTraces.traceId();
        TraceId newerTrace = TestTraces.traceId();
        writer.write(IngestBatchBuilder.aBatch()
                .receivedAt(DAY.plus(Duration.ofMinutes(5)))
                .span(
                        aSpan().traceId(olderTrace)
                                .spanId(sharedSpanId.toHex())
                                .name("older-op")
                                .start(DAY.plusSeconds(10))
                                .build(),
                        "span-lookup-x")
                .span(
                        aSpan().traceId(newerTrace)
                                .spanId(sharedSpanId.toHex())
                                .name("newer-op")
                                .start(DAY.plusSeconds(50))
                                .build(),
                        "span-lookup-y")
                .build());
        TestRoles.asQuery();

        ResponseEntity<String> response = get("/api/v2/spans/" + sharedSpanId.toHex());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode matches = mapper.readTree(response.getBody());
        assertThat(matches.get("spanId").asString()).isEqualTo(sharedSpanId.toHex());
        JsonNode list = matches.get("matches");
        assertThat(list.size()).isEqualTo(2);
        assertThat(list.get(0).get("traceId").asString()).isEqualTo(newerTrace.toHex());
        assertThat(list.get(0).get("spanName").asString()).isEqualTo("newer-op");
        assertThat(list.get(0).get("serviceName").asString()).isEqualTo("span-lookup-y");
        assertThat(list.get(0).get("start").asString())
                .isEqualTo(DAY.plusSeconds(50).toString());
        assertThat(list.get(1).get("traceId").asString()).isEqualTo(olderTrace.toHex());
    }

    @Test
    @DisplayName("одно совпадение и ни одного совпадения — оба успешные ответы")
    void given_singleAndNoMatch_when_fetched_then_oneAndEmpty() {
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(2)), WIDTH);
        SpanId spanId = TestTraces.spanId();
        TraceId traceId = TestTraces.traceId();
        writer.write(IngestBatchBuilder.aBatch()
                .receivedAt(DAY.plus(Duration.ofMinutes(5)))
                .span(
                        aSpan().traceId(traceId)
                                .spanId(spanId.toHex())
                                .name("only-op")
                                .start(DAY.plusSeconds(20))
                                .build(),
                        "span-lookup-single")
                .build());
        TestRoles.asQuery();

        JsonNode single = mapper.readTree(get("/api/v2/spans/" + spanId.toHex()).getBody());
        assertThat(single.get("matches").size()).isEqualTo(1);
        assertThat(single.get("matches").get(0).get("traceId").asString()).isEqualTo(traceId.toHex());

        JsonNode none = mapper.readTree(
                get("/api/v2/spans/" + TestTraces.spanId().toHex()).getBody());
        assertThat(none.get("matches").size()).isZero();
    }

    @Test
    @DisplayName("неразбираемый идентификатор спана даёт 400 INVALID_SPAN_ID")
    void given_badSpanId_when_fetched_then_invalidSpanId() {
        ResponseEntity<String> response = get("/api/v2/spans/zzz");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(mapper.readTree(response.getBody()).get("code").asString()).isEqualTo("INVALID_SPAN_ID");
    }

    private ResponseEntity<String> get(String path) {
        return rest.exchange(path, HttpMethod.GET, HttpTestSupport.bearer(issuer.reader()), String.class);
    }
}
