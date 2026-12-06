package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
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
import ru.aasmc.tracing.collector.persistence.OperationProjectionRepository;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.testmodel.domain.IdpScenario;
import ru.aasmc.tracing.testinfra.TestJwtIssuer;
import ru.aasmc.tracing.testinfra.TestRoles;

/**
 * Дымовая проверка REST-монтажа шага a: каждая конечная точка отвечает через настоящий HTTP с настоящим JWT,
 * без токена — 401, без scope — 403, health открыт, ошибки приходят problem detail'ом с кодом. Детальные
 * контракты ответов проверяют специализированные HTTP-тесты контроллеров.
 */
@QueryApiIT(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "tcs.business-operations.definitions[0].name=idp.login",
            "tcs.business-operations.definitions[0].description=One end-user login at the IdP",
            "tcs.business-operations.definitions[0].keys[0]=" + IdpScenario.SESSION_KEY,
            "tcs.business-operations.definitions[0].keys[1]=" + IdpScenario.CODE_KEY
        })
@AutoConfigureTestRestTemplate
class RestWiringSmokeIT {

    private static final Instant DAY = Instant.parse("2036-01-01T00:00:00Z");

    private final TestRestTemplate rest;
    private final TestJwtIssuer issuer;
    private final IdpLoginFixture fixture;
    private final OperationProjector projector;
    private final OperationProjectionRepository projection;
    private final BusinessOperationProperties definitions;

    RestWiringSmokeIT(
            TestRestTemplate rest,
            TestJwtIssuer issuer,
            SpanBatchWriter writer,
            PartitionRepository partitions,
            OperationProjector projector,
            OperationProjectionRepository projection,
            BusinessOperationProperties definitions) {
        this.rest = rest;
        this.issuer = issuer;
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
    @DisplayName("каждая конечная точка отвечает с токеном читателя")
    void given_readerToken_when_allEndpointsCalled_then_ok() {
        IdpLoginFixture.Login login = fixture.seed(DAY);
        projector.runOnce();
        HttpEntity<Void> reader = bearer(issuer.reader());

        ResponseEntity<String> trace = exchange("/api/v2/traces/" + login.t1().toHex(), reader);
        assertThat(trace.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(trace.getBody())
                .contains("\"traceId\":\"" + login.t1().toHex() + "\"")
                .contains("\"rootSpanName\":\"POST /login\"")
                .contains("\"resources\"");

        ResponseEntity<String> span = exchange("/api/v2/spans/" + login.s1().toHex(), reader);
        assertThat(span.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(span.getBody()).contains(login.t1().toHex());

        ResponseEntity<String> page = exchange(
                "/api/v2/traces?attr." + IdpScenario.SESSION_KEY + "=" + login.session() + "&from=" + DAY + "&to="
                        + DAY.plus(Duration.ofHours(1)),
                reader);
        assertThat(page.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(page.getBody()).contains(login.t2().toHex());

        ResponseEntity<String> keys = exchange("/api/v2/attribute-keys", reader);
        assertThat(keys.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(keys.getBody()).contains(IdpScenario.SESSION_KEY);

        ResponseEntity<String> definitions = exchange("/api/v2/business-operation-definitions", reader);
        assertThat(definitions.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(definitions.getBody()).contains("idp.login").contains("seenInWindow");

        ResponseEntity<String> operation = exchange(
                "/api/v2/business-operations/idp.login?key=" + IdpScenario.SESSION_KEY + "&value=" + login.session(),
                reader);
        assertThat(operation.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(operation.getBody()).contains("\"primaryValues\":[\"" + login.session() + "\"]");

        ResponseEntity<String> traceOperations =
                exchange("/api/v2/traces/" + login.t3().toHex() + "/business-operations", reader);
        assertThat(traceOperations.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(traceOperations.getBody()).contains("idp.login");

        assertThat(exchange("/api/v2/analytics", reader).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(exchange("/api/v2/analytics/attribute-values?key=" + IdpScenario.SESSION_KEY + "&limit=1", reader)
                        .getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(exchange("/api/v2/important-operations", reader).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    @Test
    @DisplayName("без токена — 401, без scope — 403, health и документ OpenAPI открыты")
    void given_noOrWrongToken_when_called_then_securedAndPublicEndpoints() {
        assertThat(rest.getForEntity("/api/v2/attribute-keys", String.class).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange(
                                "/api/v2/attribute-keys",
                                bearer(issuer.token("nobody").mint()))
                        .getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(rest.getForEntity("/actuator/health", String.class).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(rest.getForEntity("/v3/api-docs", String.class).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    @Test
    @DisplayName("неизвестный трейс и неразбираемый идентификатор отвечают problem detail с кодом")
    void given_unknownTraceAndBadId_when_called_then_problemDetails() {
        ResponseEntity<String> notFound =
                exchange("/api/v2/traces/" + TestTraces.traceId().toHex(), bearer(issuer.reader()));
        assertThat(notFound.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(notFound.getBody()).contains("TRACE_NOT_FOUND");

        ResponseEntity<String> badId = exchange("/api/v2/traces/not-a-trace", bearer(issuer.reader()));
        assertThat(badId.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(badId.getBody()).contains("INVALID_TRACE_ID");
    }

    private ResponseEntity<String> exchange(String path, HttpEntity<Void> entity) {
        return rest.exchange(path, HttpMethod.GET, entity, String.class);
    }

    private static HttpEntity<Void> bearer(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return new HttpEntity<>(headers);
    }
}
