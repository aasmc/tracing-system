package ru.aasmc.opentelemetrydemo.idp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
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
import ru.aasmc.tracing.starter.SearchableAttributeKeys;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@AutoConfigureMockMvc
@Import(SpanCapture.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@DisplayName("Трёхшаговый вход через IdP")
class IdpLoginTests {

    private static final AccountAuditStubs DOWNSTREAM = new AccountAuditStubs(new SyntheticUsers()).start();

    private final MockMvcTester mvc;
    private final IdpLoginService loginService;
    private final SearchableAttributeKeys searchableKeys;
    private final SpanCapture spanCapture;
    private final LoginWorkflowBuilder workflows = new LoginWorkflowBuilder(new SyntheticUsers());

    IdpLoginTests(
            MockMvcTester mvc,
            IdpLoginService loginService,
            SearchableAttributeKeys searchableKeys,
            SpanCapture spanCapture) {
        this.mvc = mvc;
        this.loginService = loginService;
        this.searchableKeys = searchableKeys;
        this.spanCapture = spanCapture;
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
    void resetFixtures() {
        spanCapture.reset();
        DOWNSTREAM.reset();
    }

    @Test
    @DisplayName("Три запроса связываются идентификатором сессии и хешем кода")
    void threeLoginStepsShareTheSessionIdAndTheHashedCode() {
        LoginWorkflowBuilder.LoginWorkflow workflow = workflows.existingScenario();
        JsonNode first = post("/demo/login/first-factor", workflow.firstFactorRequest());
        String sessionId = first.get("sessionId").asString();
        JsonNode second = post("/demo/login/second-factor", workflow.secondFactorRequest(sessionId));
        String code = second.get("authorizationCode").asString();
        post("/demo/login/token", workflow.tokenRequest(code));

        Map<String, Object> firstFactor = serverSpanAttributes("/demo/login/first-factor");
        Map<String, Object> secondFactor = serverSpanAttributes("/demo/login/second-factor");
        Map<String, Object> token = serverSpanAttributes("/demo/login/token");
        assertThat(firstFactor)
                .containsEntry("idp.auth_session_id", sessionId)
                .containsEntry("user_id", "u-42")
                .containsEntry("auth.factor", "PASSWORD")
                .containsEntry("client_id", "bookstore-web");
        assertThat(secondFactor)
                .containsEntry("idp.auth_session_id", sessionId)
                .containsEntry("user_id", "u-42")
                .containsEntry("client_id", "bookstore-web")
                .containsEntry("auth.factor", "SMS")
                .containsEntry("oauth.authorization_code", Hashes.sha256(code))
                .containsEntry("otp.attempt", 1L);
        assertThat(token)
                .containsEntry("oauth.authorization_code", Hashes.sha256(code))
                .containsEntry("client_id", "bookstore-web")
                .containsEntry("user_id", "u-42");
        assertThat(searchableKeys.contains("idp.auth_session_id")).isTrue();
        assertThat(searchableKeys.contains("oauth.authorization_code")).isTrue();
        assertThat(searchableKeys.contains("otp.attempt")).isFalse();
        assertThat(AopUtils.isAopProxy(loginService)).isTrue();
    }

    @Test
    @DisplayName("Неизвестная сессия возвращает ответ 400")
    void unknownSessionIsABadRequest() {
        MvcTestResult result = mvc.post()
                .uri("/demo/login/second-factor")
                .contentType(MediaType.APPLICATION_JSON)
                .content(JsonMapper.shared()
                        .writeValueAsString(Map.of("sessionId", "as-unknown", "otp", "1", "attempt", 1)))
                .exchange();
        assertThat(result).hasStatus(400);
    }

    private JsonNode post(String path, Object body) {
        MvcTestResult result = mvc.post()
                .uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .content(JsonMapper.shared().writeValueAsString(body))
                .exchange();
        assertThat(result).hasStatusOk();
        return JsonMapper.shared().readTree(result.getResponse().getContentAsByteArray());
    }

    private Map<String, Object> serverSpanAttributes(String path) {
        SpanData span = await().atMost(Duration.ofSeconds(5)).until(() -> serverSpan(path), value -> value != null);
        return span.getAttributes().asMap().entrySet().stream()
                .collect(java.util.stream.Collectors.toMap(
                        entry -> entry.getKey().getKey(), Map.Entry::getValue));
    }

    private SpanData serverSpan(String path) {
        List<SpanData> finished = spanCapture.finishedSpans();
        return finished.stream()
                .filter(span -> path.equals(span.getAttributes().get(AttributeKey.stringKey("uri")))
                        || span.getName().contains(path))
                .findFirst()
                .orElse(null);
    }
}
