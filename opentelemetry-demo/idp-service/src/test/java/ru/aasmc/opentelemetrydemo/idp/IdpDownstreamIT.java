package ru.aasmc.opentelemetrydemo.idp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestConstructor;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import ru.aasmc.opentelemetrydemo.testmodel.AccountAuditStubs;
import ru.aasmc.opentelemetrydemo.testmodel.LoginWorkflowBuilder;
import ru.aasmc.opentelemetrydemo.testmodel.SpanCapture;
import ru.aasmc.opentelemetrydemo.testmodel.SyntheticUsers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@AutoConfigureMockMvc
@Import(SpanCapture.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@DisplayName("L-05: propagation и ошибки downstream IdP")
class IdpDownstreamIT {

    private static final AccountAuditStubs DOWNSTREAM = new AccountAuditStubs(new SyntheticUsers()).start();

    private final MockMvcTester mvc;
    private final SpanCapture spanCapture;
    private final LoginWorkflowBuilder workflows = new LoginWorkflowBuilder(new SyntheticUsers());

    IdpDownstreamIT(MockMvcTester mvc, SpanCapture spanCapture) {
        this.mvc = mvc;
        this.spanCapture = spanCapture;
    }

    @DynamicPropertySource
    static void downstreamProperties(DynamicPropertyRegistry registry) {
        registry.add(
                "idp.downstream.account.base-url",
                () -> DOWNSTREAM.accountBaseUrl().toString());
        registry.add(
                "idp.downstream.audit.base-url", () -> DOWNSTREAM.auditBaseUrl().toString());
        registry.add("idp.downstream.account.read-timeout", () -> "150ms");
        registry.add("idp.downstream.audit.read-timeout", () -> "150ms");
    }

    @AfterAll
    static void stopDownstream() {
        DOWNSTREAM.close();
    }

    @BeforeEach
    void resetFixtures() {
        spanCapture.reset();
        DOWNSTREAM.reset();
    }

    @Test
    @DisplayName("RestClient передаёт traceparent текущего трейса в account и audit")
    void traceparentBelongsToEachCurrentServerTrace() {
        LoginWorkflowBuilder.LoginWorkflow workflow = workflows.existingScenario();
        String sessionId = body(post("/demo/login/first-factor", workflow.firstFactorRequest(), 200))
                .get("sessionId")
                .asString();
        String code = body(post("/demo/login/second-factor", workflow.secondFactorRequest(sessionId), 200))
                .get("authorizationCode")
                .asString();
        post("/demo/login/token", workflow.tokenRequest(code), 200);

        SpanData first = serverSpan("/demo/login/first-factor");
        SpanData second = serverSpan("/demo/login/second-factor");
        SpanData token = serverSpan("/demo/login/token");
        List<AccountAuditStubs.CapturedRequest> accountRequests = DOWNSTREAM.accountRequests();
        assertThat(accountRequests)
                .extracting(AccountAuditStubs.CapturedRequest::path)
                .containsExactly("/internal/accounts/password-verifications", "/internal/accounts/otp-verifications");
        assertThat(traceId(accountRequests.get(0).traceparent())).isEqualTo(first.getTraceId());
        assertThat(traceId(accountRequests.get(1).traceparent())).isEqualTo(second.getTraceId());
        assertThat(DOWNSTREAM.auditRequests()).singleElement().satisfies(request -> {
            assertThat(request.path()).isEqualTo("/internal/audit/token-events");
            assertThat(traceId(request.traceparent())).isEqualTo(token.getTraceId());
        });
    }

    @Test
    @DisplayName("Превышение настроенного read-timeout возвращает 504")
    void delayedAccountReturnsGatewayTimeout() {
        DOWNSTREAM.stubPasswordDelay(Duration.ofMillis(500));

        JsonNode response = body(post(
                "/demo/login/first-factor",
                Map.of("clientId", "bookstore-web", "username", "u-42", "password", "secret"),
                504));

        assertThat(response.get("code").asString()).isEqualTo("DOWNSTREAM_CALL_FAILED");
        assertThat(response.get("service").asString()).isEqualTo("account-service");
    }

    @Test
    @DisplayName("Ошибка account и недоступность audit возвращают 502 с именем сервиса")
    void downstreamErrorsReturnBadGateway() {
        DOWNSTREAM.stubPasswordStatus(503);
        JsonNode account = body(post(
                "/demo/login/first-factor",
                Map.of("clientId", "bookstore-web", "username", "u-42", "password", "secret"),
                502));
        assertThat(account.get("code").asString()).isEqualTo("DOWNSTREAM_CALL_FAILED");
        assertThat(account.get("service").asString()).isEqualTo("account-service");

        DOWNSTREAM.reset();
        LoginWorkflowBuilder.LoginWorkflow workflow = workflows.existingScenario();
        String sessionId = body(post("/demo/login/first-factor", workflow.firstFactorRequest(), 200))
                .get("sessionId")
                .asString();
        String code = body(post("/demo/login/second-factor", workflow.secondFactorRequest(sessionId), 200))
                .get("authorizationCode")
                .asString();
        DOWNSTREAM.stubTokenStatus(500);

        JsonNode audit = body(post("/demo/login/token", workflow.tokenRequest(code), 502));
        assertThat(audit.get("code").asString()).isEqualTo("DOWNSTREAM_CALL_FAILED");
        assertThat(audit.get("service").asString()).isEqualTo("audit-service");
    }

    private MvcTestResult post(String path, Object request, int status) {
        MvcTestResult result = mvc.post()
                .uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .content(JsonMapper.shared().writeValueAsString(request))
                .exchange();
        assertThat(result).hasStatus(status);
        return result;
    }

    private JsonNode body(MvcTestResult result) {
        return JsonMapper.shared().readTree(result.getResponse().getContentAsByteArray());
    }

    private SpanData serverSpan(String path) {
        return await().atMost(Duration.ofSeconds(5)).until(() -> findServerSpan(path), value -> value != null);
    }

    private SpanData findServerSpan(String path) {
        return spanCapture.finishedSpans().stream()
                .filter(span -> span.getKind() == SpanKind.SERVER)
                .filter(span -> path.equals(span.getAttributes().get(AttributeKey.stringKey("uri")))
                        || span.getName().contains(path))
                .findFirst()
                .orElse(null);
    }

    private static String traceId(String traceparent) {
        assertThat(traceparent).matches("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}");
        return traceparent.split("-")[1];
    }
}
