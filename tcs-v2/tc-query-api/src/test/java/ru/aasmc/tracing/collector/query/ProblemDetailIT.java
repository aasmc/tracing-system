package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.Statement;
import javax.sql.DataSource;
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
import ru.aasmc.tracing.collector.testmodel.domain.IdpScenario;
import ru.aasmc.tracing.testinfra.TestIds;
import ru.aasmc.tracing.testinfra.TestJwtIssuer;
import ru.aasmc.tracing.testinfra.TestRoles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Каталог ошибок API: каждый код доходит до HTTP со статусом, типом {@code application/problem+json},
 * свойством {@code code}, заголовком и описанием. Таймаут запроса вызывается настоящей блокировкой таблиц —
 * поиск честно упирается в {@code statement-timeout} базы, без подмен сервисов.
 */
@QueryApiIT(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "tcs.query.statement-timeout=500ms",
            "tcs.business-operations.definitions[0].name=idp.login",
            "tcs.business-operations.definitions[0].keys[0]=" + IdpScenario.SESSION_KEY,
            "tcs.business-operations.definitions[0].keys[1]=" + IdpScenario.CODE_KEY
        })
@AutoConfigureTestRestTemplate
class ProblemDetailIT {

    private final TestRestTemplate rest;
    private final TestJwtIssuer issuer;
    private final ObjectMapper mapper;
    private final DataSource dataSource;

    ProblemDetailIT(TestRestTemplate rest, TestJwtIssuer issuer, ObjectMapper mapper, DataSource dataSource) {
        this.rest = rest;
        this.issuer = issuer;
        this.mapper = mapper;
        this.dataSource = dataSource;
    }

    @Test
    @DisplayName("каждый код ошибки параметров и поиска доходит до HTTP с полной формой problem detail")
    void given_errorPaths_when_called_then_problemDetails() {
        TraceId unknown = TestTraces.traceId();
        assertProblem(get("/api/v2/traces/bad"), HttpStatus.BAD_REQUEST, "INVALID_TRACE_ID");
        assertProblem(get("/api/v2/spans/bad"), HttpStatus.BAD_REQUEST, "INVALID_SPAN_ID");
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
        assertProblem(
                get("/api/v2/business-operations/idp.login?key=user_id&value=u"),
                HttpStatus.BAD_REQUEST,
                "KEY_NOT_IN_DEFINITION");
        assertProblem(get("/api/v2/traces/" + unknown.toHex()), HttpStatus.NOT_FOUND, "TRACE_NOT_FOUND");
        assertProblem(
                get("/api/v2/business-operations/no.such?key=a&value=b"), HttpStatus.NOT_FOUND, "UNKNOWN_DEFINITION");
    }

    @Test
    @DisplayName("нечисловой search limit получает generic 400 без кода ошибки UUID настройки")
    void given_malformedSearchLimit_when_called_then_genericBadRequest() {
        ResponseEntity<String> response = get("/api/v2/traces?attr.a=1&limit=not-a-number");

        assertProblem(response, HttpStatus.BAD_REQUEST, "INVALID_REQUEST_PARAMETER");
        assertThat(response.getBody()).doesNotContain("INVALID_SETTINGS_ID");
    }

    @Test
    @DisplayName("заблокированный дольше таймаута оператора поиск отвечает 503 QUERY_TIMEOUT")
    void given_lockedTables_when_searched_then_queryTimeout() throws Exception {
        TestRoles.clear();
        try (Connection blocker = dataSource.getConnection();
                Statement statement = blocker.createStatement()) {
            TestRoles.asQuery();
            blocker.setAutoCommit(false);
            statement.execute("LOCK TABLE tc.span IN ACCESS EXCLUSIVE MODE");
            statement.execute("LOCK TABLE tc.trace_attribute IN ACCESS EXCLUSIVE MODE");
            try {
                assertProblem(
                        get("/api/v2/traces?attr.tcs.test.search-key=" + TestIds.name("v")),
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "QUERY_TIMEOUT");
            } finally {
                blocker.rollback();
            }
        }
    }

    private void assertProblem(ResponseEntity<String> response, HttpStatus status, String code) {
        assertThat(response.getStatusCode()).isEqualTo(status);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        JsonNode problem = mapper.readTree(response.getBody());
        assertThat(problem.get("code").asString()).isEqualTo(code);
        assertThat(problem.get("title").asString()).isEqualTo(code);
        assertThat(problem.get("status").asInt()).isEqualTo(status.value());
        assertThat(problem.get("detail").asString()).isNotBlank();
    }

    private ResponseEntity<String> get(String path) {
        return rest.exchange(path, HttpMethod.GET, HttpTestSupport.bearer(issuer.reader()), String.class);
    }
}
