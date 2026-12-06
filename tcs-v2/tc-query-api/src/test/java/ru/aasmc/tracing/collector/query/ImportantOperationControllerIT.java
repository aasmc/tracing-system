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
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.ImportantTraceCopy;
import ru.aasmc.tracing.collector.persistence.ImportantTraceWriter;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.collector.testmodel.domain.IdpScenario;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TestJwtIssuer;
import ru.aasmc.tracing.testinfra.TestRoles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@QueryApiIT(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "tcs.business-operations.definitions[0].name=important.login",
            "tcs.business-operations.definitions[0].keys[0]=" + IdpScenario.SESSION_KEY,
            "tcs.business-operations.definitions[0].keys[1]=" + IdpScenario.CODE_KEY
        })
@AutoConfigureTestRestTemplate
class ImportantOperationControllerIT {

    private static final Instant DAY = Instant.parse("2037-04-01T00:00:00Z");
    private static final Instant NOW = DAY.plus(Duration.ofHours(2));
    private static final Instant EXPIRES = NOW.plus(Duration.ofDays(1));

    private final TestRestTemplate rest;
    private final TestJwtIssuer issuer;
    private final ObjectMapper mapper;
    private final SpanBatchWriter writer;
    private final PartitionRepository partitions;
    private final ImportantTraceWriter importantWriter;
    private final OperationProjector projector;
    private final ru.aasmc.tracing.collector.persistence.OperationProjectionRepository projection;
    private final MutableClock clock;
    private final NamedParameterJdbcTemplate jdbc;
    private final IdpLoginFixture fixture;
    private final List<TraceId> traceIds = new ArrayList<>();

    ImportantOperationControllerIT(
            TestRestTemplate rest,
            TestJwtIssuer issuer,
            ObjectMapper mapper,
            SpanBatchWriter writer,
            PartitionRepository partitions,
            ImportantTraceWriter importantWriter,
            OperationProjector projector,
            ru.aasmc.tracing.collector.persistence.OperationProjectionRepository projection,
            MutableClock clock,
            NamedParameterJdbcTemplate jdbc) {
        this.rest = rest;
        this.issuer = issuer;
        this.mapper = mapper;
        this.writer = writer;
        this.partitions = partitions;
        this.importantWriter = importantWriter;
        this.projector = projector;
        this.projection = projection;
        this.clock = clock;
        this.jdbc = jdbc;
        this.fixture = new IdpLoginFixture(writer, partitions);
    }

    @AfterEach
    void cleanUp() {
        TestRoles.clear();
        jdbc.update("DELETE FROM tc.operation_instance WHERE definition_name = 'important.login'", Map.of());
        if (!traceIds.isEmpty()) {
            List<UUID> ids = traceIds.stream().map(TraceId::toUuid).toList();
            jdbc.update("DELETE FROM tc.operation_work_request WHERE trace_id IN (:ids)", Map.of("ids", ids));
            jdbc.update("DELETE FROM tc.important_trace WHERE trace_id IN (:ids)", Map.of("ids", ids));
            jdbc.update("DELETE FROM tc.trace_attribute WHERE trace_id IN (:ids)", Map.of("ids", ids));
            jdbc.update("DELETE FROM tc.span WHERE trace_id IN (:ids)", Map.of("ids", ids));
        }
        importantWriter.deleteOrphanedResources(100);
        clock.reset();
    }

    @Test
    @DisplayName(
            "важные операции имеют стабильный keyset, definition/errorsOnly/time filters и partial после ordinary expiry")
    void keysetFiltersAndPartial() {
        IdpLoginFixture.Login login = fixture.seed(DAY);
        traceIds.addAll(List.of(login.t1(), login.t2(), login.t3()));
        TraceId second = seedOperation("important-second", DAY);
        seedOperation("ordinary-only", DAY);
        projector.runOnce();
        copyImportant(login.t1(), EXPIRES);
        copyImportant(second, EXPIRES);
        projector.runOnce();
        dropOrdinary(login.t2());
        dropOrdinary(login.t3());
        assertThat(projection.findByCorrelation(
                        "important.login",
                        new ru.aasmc.tracing.collector.domain.operation.KeyValue(
                                IdpScenario.SESSION_KEY, login.session())))
                .isPresent();

        JsonNode firstPage = okJson("/api/v2/important-operations?definition=important.login&limit=1");
        assertThat(firstPage.get("operations")).hasSize(1);
        assertThat(firstPage.get("nextCursor").asString())
                .as(firstPage.toString())
                .isNotBlank();
        String firstId = firstPage.get("operations").get(0).get("id").asString();
        JsonNode secondPage = okJson("/api/v2/important-operations?definition=important.login&limit=1&cursor="
                + firstPage.get("nextCursor").asString());
        assertThat(secondPage.get("operations")).hasSize(1);
        assertThat(secondPage.get("nextCursor").isNull()).isTrue();
        assertThat(secondPage.get("operations").get(0).get("id").asString()).isNotEqualTo(firstId);

        List<JsonNode> all = new ArrayList<>();
        all.add(firstPage.get("operations").get(0));
        all.add(secondPage.get("operations").get(0));
        JsonNode partial = all.stream()
                .filter(operation -> operation.get("primaryValues").toString().contains(login.session()))
                .findFirst()
                .orElseThrow();
        assertThat(partial.get("important").asBoolean()).isTrue();
        assertThat(partial.get("partial").asBoolean()).isTrue();
        assertThat(partial.get("availableTraceCount").asInt()).isEqualTo(1);
        assertThat(partial.get("errorTraceCount").asInt()).isZero();
        assertThat(partial.get("hasErrors").asBoolean()).isTrue();
        assertThat(partial.get("start").asString()).isEqualTo(DAY.toString());

        JsonNode errors = okJson("/api/v2/important-operations?definition=important.login&errorsOnly=true");
        assertThat(errors.get("operations")).hasSize(1);
        assertThat(errors.get("operations").get(0).get("primaryValues").toString())
                .contains(login.session());
        JsonNode outsideTime = okJson("/api/v2/important-operations?from=" + DAY.plusSeconds(1) + "&to=" + NOW);
        assertThat(outsideTime.get("operations")).isEmpty();
        assertProblem("/api/v2/important-operations?definition=missing", "UNKNOWN_OPERATION_DEFINITION");
        assertProblem("/api/v2/important-operations?from=not-time", "INVALID_TIME_RANGE");
        assertProblem("/api/v2/important-operations?cursor=bad", "INVALID_CURSOR");
        assertProblem("/api/v2/important-operations?limit=101", "INVALID_REQUEST_PARAMETER");
    }

    @Test
    @DisplayName("important operation исчезает из выдачи ровно при registry expiry даже до cleanup проекции")
    void importantOperationExpiry() {
        TraceId traceId = seedOperation("expires", DAY);
        projector.runOnce();
        Instant expiresAt = NOW.plus(Duration.ofHours(1));
        copyImportant(traceId, expiresAt);
        projector.runOnce();
        assertThat(okJson("/api/v2/important-operations").get("operations")).hasSize(1);

        clock.setInstant(expiresAt);

        assertThat(okJson("/api/v2/important-operations").get("operations")).isEmpty();
    }

    private TraceId seedOperation(String session, Instant start) {
        TraceId traceId = TestTraces.traceId();
        traceIds.add(traceId);
        clock.setInstant(NOW);
        TestRoles.asIngester();
        var span = aSpan().traceId(traceId)
                .spanId(TestTraces.spanId().toHex())
                .start(start)
                .attributes(attributes().put(IdpScenario.SESSION_KEY, session).build());
        writer.write(IngestBatchBuilder.aBatch()
                .receivedAt(start.plus(Duration.ofMinutes(5)))
                .searchableKeys(IdpScenario.SESSION_KEY)
                .span(span.build(), "important-operation-test")
                .build());
        TestRoles.asQuery();
        return traceId;
    }

    private void copyImportant(TraceId traceId, Instant expiresAt) {
        TestRoles.asIngester();
        importantWriter.copyImportant(
                List.of(new ImportantTraceCopy(
                        traceId.toUuid(),
                        DAY.plus(Duration.ofMinutes(5)),
                        DAY.plus(Duration.ofMinutes(5)),
                        false,
                        List.of(new ImportantTraceCopy.RuleMatch(UUID.randomUUID(), "Important", expiresAt)))),
                NOW);
        TestRoles.asQuery();
    }

    private void dropOrdinary(TraceId traceId) {
        TestRoles.clear();
        jdbc.update("DELETE FROM tc.trace_attribute WHERE trace_id = :id", Map.of("id", traceId.toUuid()));
        jdbc.update("DELETE FROM tc.span WHERE trace_id = :id", Map.of("id", traceId.toUuid()));
        TestRoles.asQuery();
    }

    private JsonNode okJson(String path) {
        ResponseEntity<String> response = exchange(path);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return mapper.readTree(response.getBody());
    }

    private void assertProblem(String path, String code) {
        ResponseEntity<String> response = exchange(path);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(mapper.readTree(response.getBody()).get("code").asString()).isEqualTo(code);
    }

    private ResponseEntity<String> exchange(String path) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(issuer.reader());
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
    }
}
