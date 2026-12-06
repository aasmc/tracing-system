package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;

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
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.ImportantTraceCopy;
import ru.aasmc.tracing.collector.persistence.ImportantTraceWriter;
import ru.aasmc.tracing.collector.persistence.OperationProjectionRepository;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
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
class BusinessOperationImportanceIT {

    private static final Instant DAY = Instant.parse("2038-01-01T00:00:00Z");
    private static final Instant NOW = DAY.plus(Duration.ofHours(2));
    private static final Instant EXPIRES = NOW.plus(Duration.ofDays(1));

    private final BusinessOperationService service;
    private final TestRestTemplate rest;
    private final TestJwtIssuer issuer;
    private final ObjectMapper mapper;
    private final ImportantTraceWriter importantWriter;
    private final OperationProjector projector;
    private final OperationProjectionRepository projection;
    private final BusinessOperationProperties definitions;
    private final MutableClock clock;
    private final NamedParameterJdbcTemplate jdbc;
    private final IdpLoginFixture fixture;
    private final List<TraceId> traceIds = new ArrayList<>();

    BusinessOperationImportanceIT(
            BusinessOperationService service,
            TestRestTemplate rest,
            TestJwtIssuer issuer,
            ObjectMapper mapper,
            SpanBatchWriter writer,
            PartitionRepository partitions,
            ImportantTraceWriter importantWriter,
            OperationProjector projector,
            OperationProjectionRepository projection,
            BusinessOperationProperties definitions,
            MutableClock clock,
            NamedParameterJdbcTemplate jdbc) {
        this.service = service;
        this.rest = rest;
        this.issuer = issuer;
        this.mapper = mapper;
        this.importantWriter = importantWriter;
        this.projector = projector;
        this.projection = projection;
        this.definitions = definitions;
        this.clock = clock;
        this.jdbc = jdbc;
        this.fixture = new IdpLoginFixture(writer, partitions);
    }

    @BeforeEach
    void setUp() {
        TestRoles.asQuery();
        clock.setInstant(NOW);
        ProjectionTestSupport.reset(projection, definitions);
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
    @DisplayName("ordinary операция имеет important=false, а важная non-partial операция — true в service и HTTP")
    void ordinaryAndNonPartialImportant() {
        IdpLoginFixture.Login login = fixture.seed(DAY);
        traceIds.addAll(List.of(login.t1(), login.t2(), login.t3()));
        projector.runOnce();

        assertThat(read(login).important()).isFalse();
        assertThat(httpRead(login).get("important").asBoolean()).isFalse();
        copyImportant(login.t1());
        projector.runOnce();

        BusinessOperationView view = read(login);
        assertThat(view.important()).isTrue();
        assertThat(view.partial()).isFalse();
        assertThat(view.traces()).hasSize(3);
        JsonNode http = httpRead(login);
        assertThat(http.get("important").asBoolean()).isTrue();
        assertThat(http.get("partial").asBoolean()).isFalse();
        assertThat(http.get("traces")).hasSize(3);
    }

    @Test
    @DisplayName("важная partial операция сохраняет important=true, а после последнего expiry пустой ответ имеет false")
    void partialAndExpiredImportance() {
        IdpLoginFixture.Login login = fixture.seed(DAY);
        traceIds.addAll(List.of(login.t1(), login.t2(), login.t3()));
        projector.runOnce();
        copyImportant(login.t1());
        projector.runOnce();
        dropOrdinary(login.t2());
        dropOrdinary(login.t3());

        BusinessOperationView partial = read(login);
        assertThat(partial.important()).isTrue();
        assertThat(partial.partial()).isTrue();
        assertThat(partial.traces()).hasSize(1);
        JsonNode httpPartial = httpRead(login);
        assertThat(httpPartial.get("important").asBoolean()).isTrue();
        assertThat(httpPartial.get("partial").asBoolean()).isTrue();

        clock.setInstant(EXPIRES);

        BusinessOperationView expired = read(login);
        assertThat(expired.important()).isFalse();
        assertThat(expired.traces()).hasSize(1);
        assertThat(expired.traces().getFirst().summary().important()).isFalse();
        assertThat(httpRead(login).get("important").asBoolean()).isFalse();

        dropOrdinary(login.t1());
        BusinessOperationView unavailable = read(login);
        assertThat(unavailable.important()).isFalse();
        assertThat(unavailable.traces()).isEmpty();
        ResponseEntity<String> response = get(login);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode httpExpired = mapper.readTree(response.getBody());
        assertThat(httpExpired.get("important").asBoolean()).isFalse();
        assertThat(httpExpired.get("traces")).isEmpty();
    }

    private BusinessOperationView read(IdpLoginFixture.Login login) {
        return service.operation("important.login", new KeyValue(IdpScenario.SESSION_KEY, login.session()));
    }

    private JsonNode httpRead(IdpLoginFixture.Login login) {
        ResponseEntity<String> response = get(login);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return mapper.readTree(response.getBody());
    }

    private ResponseEntity<String> get(IdpLoginFixture.Login login) {
        return rest.exchange(
                "/api/v2/business-operations/important.login?key=" + IdpScenario.SESSION_KEY + "&value="
                        + login.session(),
                org.springframework.http.HttpMethod.GET,
                HttpTestSupport.bearer(issuer.reader()),
                String.class);
    }

    private void copyImportant(TraceId traceId) {
        TestRoles.asIngester();
        importantWriter.copyImportant(
                List.of(new ImportantTraceCopy(
                        traceId.toUuid(),
                        DAY.plus(Duration.ofMinutes(5)),
                        DAY.plus(Duration.ofMinutes(5)),
                        false,
                        List.of(new ImportantTraceCopy.RuleMatch(UUID.randomUUID(), "Important", EXPIRES)))),
                NOW);
        TestRoles.asQuery();
    }

    private void dropOrdinary(TraceId traceId) {
        TestRoles.clear();
        jdbc.update("DELETE FROM tc.trace_attribute WHERE trace_id = :id", Map.of("id", traceId.toUuid()));
        jdbc.update("DELETE FROM tc.span WHERE trace_id = :id", Map.of("id", traceId.toUuid()));
        TestRoles.asQuery();
    }
}
