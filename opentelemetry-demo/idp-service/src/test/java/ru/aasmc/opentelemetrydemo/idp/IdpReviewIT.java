package ru.aasmc.opentelemetrydemo.idp;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestConstructor;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import ru.aasmc.opentelemetrydemo.testmodel.AccountAuditStubs;
import ru.aasmc.opentelemetrydemo.testmodel.LoginWorkflowBuilder;
import ru.aasmc.opentelemetrydemo.testmodel.SyntheticUsers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@AutoConfigureMockMvc
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@DisplayName("Регрессии атомарности второго фактора и привязки кода")
class IdpReviewIT {

    private static final AccountAuditStubs DOWNSTREAM = new AccountAuditStubs(new SyntheticUsers()).start();

    private final MockMvcTester mvc;
    private final LoginWorkflowBuilder workflows = new LoginWorkflowBuilder(new SyntheticUsers());

    IdpReviewIT(MockMvcTester mvc) {
        this.mvc = mvc;
    }

    @DynamicPropertySource
    static void downstreamProperties(DynamicPropertyRegistry registry) {
        registry.add(
                "idp.downstream.account.base-url",
                () -> DOWNSTREAM.accountBaseUrl().toString());
        registry.add(
                "idp.downstream.audit.base-url", () -> DOWNSTREAM.auditBaseUrl().toString());
    }

    @AfterAll
    static void stopDownstream() {
        DOWNSTREAM.close();
    }

    @BeforeEach
    void resetDownstream() {
        DOWNSTREAM.reset();
    }

    @Test
    @DisplayName("Два одновременных OTP для одной сессии выпускают ровно один код")
    void concurrentSecondFactorIssuesOnlyOneCode() throws Exception {
        LoginWorkflowBuilder.LoginWorkflow workflow = workflows.existingScenario();
        String sessionId = body(post("/demo/login/first-factor", workflow.firstFactorRequest(), 200))
                .get("sessionId")
                .asString();
        CyclicBarrier start = new CyclicBarrier(2);
        DOWNSTREAM.stubOtpDelay(Duration.ofMillis(200));
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<MvcTestResult> first = executor.submit(() -> secondFactor(sessionId, 1, start));
            Future<MvcTestResult> second = executor.submit(() -> secondFactor(sessionId, 1, start));
            List<MvcTestResult> responses = List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));

            assertThat(responses)
                    .extracting(response -> response.getResponse().getStatus())
                    .containsExactlyInAnyOrder(200, 400);
            JsonNode success = responses.stream()
                    .filter(response -> response.getResponse().getStatus() == 200)
                    .map(this::body)
                    .findFirst()
                    .orElseThrow();
            JsonNode failure = responses.stream()
                    .filter(response -> response.getResponse().getStatus() == 400)
                    .map(this::body)
                    .findFirst()
                    .orElseThrow();
            assertThat(success.get("status").asString()).isEqualTo("CODE_ISSUED");
            assertThat(success.get("authorizationCode").asString()).isNotBlank();
            assertThat(failure.get("status").asString()).isEqualTo("INVALID_SESSION");
            assertThat(DOWNSTREAM.accountRequests())
                    .filteredOn(request -> request.path().equals("/internal/accounts/otp-verifications"))
                    .hasSize(1);

            post(
                    "/demo/login/token",
                    workflow.tokenRequest(success.get("authorizationCode").asString()),
                    200);
            assertThat(tokenEvents().stream()
                            .filter(request -> request.body().contains("TOKEN_ISSUED"))
                            .toList())
                    .hasSize(1);
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    @DisplayName("Чужой clientId не расходует код, а выпустивший клиент затем получает токен")
    void mismatchedClientDoesNotConsumeCode() {
        LoginWorkflowBuilder.LoginWorkflow workflow = workflows.existingScenario();
        String sessionId = body(post("/demo/login/first-factor", workflow.firstFactorRequest(), 200))
                .get("sessionId")
                .asString();
        String code = body(post("/demo/login/second-factor", workflow.secondFactorRequest(sessionId), 200))
                .get("authorizationCode")
                .asString();

        JsonNode mismatch = body(post("/demo/login/token", Map.of("clientId", "other-client", "code", code), 400));

        assertThat(mismatch.get("status").asString()).isEqualTo("INVALID_AUTHORIZATION_CODE");
        assertThat(tokenEvents())
                .noneMatch(request -> request.body().contains("TOKEN_ISSUED"))
                .noneMatch(request -> request.body().contains("\"userId\":\"u-42\""));

        JsonNode redeemed = body(post("/demo/login/token", workflow.tokenRequest(code), 200));
        assertThat(redeemed.get("status").asString()).isEqualTo("TOKEN_ISSUED");
        assertThat(redeemed.get("userId").asString()).isEqualTo("u-42");
        assertThat(tokenEvents().stream()
                        .filter(request -> request.body().contains("TOKEN_ISSUED"))
                        .toList())
                .singleElement()
                .satisfies(request -> {
                    assertThat(request.body()).contains("\"clientId\":\"bookstore-web\"");
                    assertThat(request.body()).contains("\"userId\":\"u-42\"");
                });
    }

    private MvcTestResult secondFactor(String sessionId, int attempt, CyclicBarrier start) throws Exception {
        start.await(5, TimeUnit.SECONDS);
        return mvc.post()
                .uri("/demo/login/second-factor")
                .contentType(MediaType.APPLICATION_JSON)
                .content(JsonMapper.shared()
                        .writeValueAsString(Map.of("sessionId", sessionId, "otp", "123456", "attempt", attempt)))
                .exchange();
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

    private static List<AccountAuditStubs.CapturedRequest> tokenEvents() {
        return DOWNSTREAM.auditRequests().stream()
                .filter(request -> request.path().equals("/internal/audit/token-events"))
                .toList();
    }
}
