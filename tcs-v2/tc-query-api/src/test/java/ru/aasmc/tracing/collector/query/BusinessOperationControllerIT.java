package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Map;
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
import ru.aasmc.tracing.collector.persistence.OperationProjectionRepository;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.testmodel.domain.IdpScenario;
import ru.aasmc.tracing.testinfra.JdbcProbe;
import ru.aasmc.tracing.testinfra.TestJwtIssuer;
import ru.aasmc.tracing.testinfra.TestRoles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Бизнес-операции по HTTP: описания определений с пометкой {@code seenInWindow}, обход от значения,
 * операции трейса, пустая операция и коды ошибок неизвестного определения и чужого ключа.
 */
@QueryApiIT(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "tcs.business-operations.definitions[0].name=idp.login",
            "tcs.business-operations.definitions[0].description=One end-user login at the IdP",
            "tcs.business-operations.definitions[0].keys[0]=" + IdpScenario.SESSION_KEY,
            "tcs.business-operations.definitions[0].keys[1]=" + IdpScenario.CODE_KEY,
            "tcs.business-operations.definitions[1].name=never.op",
            "tcs.business-operations.definitions[1].keys[0]=tcs.test.never-indexed"
        })
@AutoConfigureTestRestTemplate
class BusinessOperationControllerIT {

    private static final Instant DAY = Instant.parse("2036-06-01T00:00:00Z");

    private final TestRestTemplate rest;
    private final TestJwtIssuer issuer;
    private final ObjectMapper mapper;
    private final IdpLoginFixture fixture;
    private final OperationProjector projector;
    private final OperationProjectionRepository projection;
    private final BusinessOperationProperties definitions;

    BusinessOperationControllerIT(
            TestRestTemplate rest,
            TestJwtIssuer issuer,
            ObjectMapper mapper,
            SpanBatchWriter writer,
            PartitionRepository partitions,
            OperationProjector projector,
            OperationProjectionRepository projection,
            BusinessOperationProperties definitions) {
        this.rest = rest;
        this.issuer = issuer;
        this.mapper = mapper;
        this.fixture = new IdpLoginFixture(writer, partitions);
        this.projector = projector;
        this.projection = projection;
        this.definitions = definitions;
    }

    @BeforeEach
    void resetProjection() {
        TestRoles.asQuery();
        ProjectionTestSupport.reset(projection, definitions);
    }

    @AfterEach
    void clearRole() {
        // фикстура оставляет роль tc_query на потоке теста
        TestRoles.clear();
    }

    @Test
    @DisplayName("описания определений помечают встреченные и никогда не индексированные ключи")
    void given_definitions_when_listed_then_keysMarkedByPresence() {
        fixture.seed(DAY);

        ResponseEntity<String> response = get("/api/v2/business-operation-definitions");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode definitions = mapper.readTree(response.getBody());
        JsonNode login = findByName(definitions, "idp.login");
        assertThat(login.get("description").asString()).isEqualTo("One end-user login at the IdP");
        assertThat(login.get("keys").get(0).get("key").asString()).isEqualTo(IdpScenario.SESSION_KEY);
        assertThat(login.get("keys").get(0).get("seenInWindow").asBoolean()).isTrue();
        assertThat(login.get("keys").get(1).get("seenInWindow").asBoolean()).isTrue();
        JsonNode never = findByName(definitions, "never.op");
        assertThat(never.get("keys").get(0).get("seenInWindow").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("операция от значения возвращает три трейса входа со связывающими значениями")
    void given_seededLogin_when_operationByValue_then_allTracesLinked() {
        IdpLoginFixture.Login login = fixture.seed(DAY);
        projector.runOnce();

        ResponseEntity<String> response = get(
                "/api/v2/business-operations/idp.login?key=" + IdpScenario.SESSION_KEY + "&value=" + login.session());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode view = mapper.readTree(response.getBody());
        assertThat(view.get("definition").asString()).isEqualTo("idp.login");
        assertThat(view.get("primaryValues").size())
                .as("response: %s", response.getBody())
                .isEqualTo(1);
        assertThat(view.get("primaryValues").get(0).asString()).isEqualTo(login.session());
        assertThat(view.get("truncated").asBoolean()).isFalse();
        assertThat(view.get("hasErrors").asBoolean()).isTrue();
        assertThat(view.get("important").asBoolean()).isFalse();
        JsonNode traces = view.get("traces");
        assertThat(traces.size()).isEqualTo(3);
        assertThat(traces.get(0).get("summary").get("traceId").asString())
                .isEqualTo(login.t1().toHex());
        assertThat(traces.get(0).get("linkingValues").get(0).get("key").asString())
                .isEqualTo(IdpScenario.SESSION_KEY);
        assertThat(traces.get(1).get("linkingValues").size()).isEqualTo(2);
    }

    @Test
    @DisplayName("операции трейса перечисляют только определения, в которых он участвует")
    void given_trace_when_operationsOfTrace_then_participatingOnly() {
        IdpLoginFixture.Login login = fixture.seed(DAY);
        projector.runOnce();
        assertThat(JdbcProbe.superuser()
                        .strings(
                                "SELECT operation_id::text FROM tc.operation_trace WHERE trace_id = :traceId",
                                Map.of("traceId", login.t3().toUuid())))
                .hasSize(1);

        ResponseEntity<String> response = get("/api/v2/traces/" + login.t3().toHex() + "/business-operations");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode operations = mapper.readTree(response.getBody());
        assertThat(operations.size()).isEqualTo(1);
        assertThat(operations.get(0).get("definition").asString()).isEqualTo("idp.login");
    }

    @Test
    @DisplayName("значение, которого нет ни у кого, даёт пустую операцию без временных границ")
    void given_unmatchedValue_when_operationByValue_then_emptyOperation() {
        ResponseEntity<String> response = get(
                "/api/v2/business-operations/idp.login?key=" + IdpScenario.SESSION_KEY + "&value=nobody-carries-this");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode view = mapper.readTree(response.getBody());
        assertThat(view.get("traces").size()).isZero();
        assertThat(view.get("start").isNull()).isTrue();
        assertThat(view.get("end").isNull()).isTrue();
        assertThat(view.get("important").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("неизвестное определение даёт 404, чужой ключ — 400")
    void given_badLookup_when_operationByValue_then_errorCodes() {
        ResponseEntity<String> unknown = get("/api/v2/business-operations/no.such?key=a&value=b");
        assertThat(unknown.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(mapper.readTree(unknown.getBody()).get("code").asString()).isEqualTo("UNKNOWN_DEFINITION");

        ResponseEntity<String> foreign = get("/api/v2/business-operations/idp.login?key=user_id&value=u-42");
        assertThat(foreign.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(foreign.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(mapper.readTree(foreign.getBody()).get("code").asString()).isEqualTo("KEY_NOT_IN_DEFINITION");
    }

    private static JsonNode findByName(JsonNode definitions, String name) {
        for (JsonNode definition : definitions) {
            if (name.equals(definition.get("name").asString())) {
                return definition;
            }
        }
        throw new AssertionError("definition not found: " + name);
    }

    private ResponseEntity<String> get(String path) {
        return rest.exchange(path, HttpMethod.GET, HttpTestSupport.bearer(issuer.reader()), String.class);
    }
}
