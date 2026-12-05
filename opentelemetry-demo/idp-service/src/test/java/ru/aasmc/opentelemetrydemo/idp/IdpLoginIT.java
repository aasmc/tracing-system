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
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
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
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("L-01: полный контракт трёхшагового входа")
class IdpLoginIT {

    private static final AccountAuditStubs DOWNSTREAM = new AccountAuditStubs(new SyntheticUsers()).start();

    private final MockMvcTester mvc;
    private final IdpLoginState state;
    private final SearchableAttributeKeys searchableKeys;
    private final SpanCapture spanCapture;
    private final LoginWorkflowBuilder workflows = new LoginWorkflowBuilder(new SyntheticUsers());

    IdpLoginIT(
            MockMvcTester mvc, IdpLoginState state, SearchableAttributeKeys searchableKeys, SpanCapture spanCapture) {
        this.mvc = mvc;
        this.state = state;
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
    @DisplayName("Успешный вход связывает три трейса, скрывает секреты и делает код одноразовым")
    void completeFlowHasExactAttributesAndRejectsReplay(CapturedOutput output) {
        LoginWorkflowBuilder.LoginWorkflow workflow = workflows.existingScenario();
        JsonNode first = body(post("/demo/login/first-factor", workflow.firstFactorRequest(), 200));
        String sessionId = first.get("sessionId").asString();
        JsonNode second = body(post("/demo/login/second-factor", workflow.secondFactorRequest(sessionId), 200));
        String code = second.get("authorizationCode").asString();
        JsonNode token = body(post("/demo/login/token", workflow.tokenRequest(code), 200));
        String accessToken = token.get("accessToken").asString();

        String codeHash = Hashes.sha256(code);
        assertThat(attributes("/demo/login/first-factor"))
                .containsEntry("idp.auth_session_id", sessionId)
                .containsEntry("user_id", "u-42")
                .containsEntry("client_id", "bookstore-web")
                .containsEntry("auth.factor", "PASSWORD");
        assertThat(attributes("/demo/login/second-factor"))
                .containsEntry("idp.auth_session_id", sessionId)
                .containsEntry("user_id", "u-42")
                .containsEntry("client_id", "bookstore-web")
                .containsEntry("auth.factor", "SMS")
                .containsEntry("oauth.authorization_code", codeHash)
                .containsEntry("otp.attempt", 1L);
        assertThat(attributes("/demo/login/token"))
                .containsEntry("user_id", "u-42")
                .containsEntry("client_id", "bookstore-web")
                .containsEntry("oauth.authorization_code", codeHash);
        assertThat(searchableKeys.contains("idp.auth_session_id")).isTrue();
        assertThat(searchableKeys.contains("oauth.authorization_code")).isTrue();
        assertThat(searchableKeys.contains("user_id")).isTrue();
        assertThat(searchableKeys.contains("client_id")).isTrue();
        assertThat(searchableKeys.contains("auth.factor")).isTrue();
        assertThat(searchableKeys.contains("otp.attempt")).isFalse();

        JsonNode replay = body(post("/demo/login/token", workflow.tokenRequest(code), 400));
        assertThat(replay.get("status").asString()).isEqualTo("INVALID_AUTHORIZATION_CODE");
        assertNoSecrets("secret", "123456", code, accessToken);
        assertThat(output.getAll()).doesNotContain("secret", "123456", code, accessToken);
    }

    @Test
    @DisplayName("Неверный пароль возвращает типизированный 401 и атрибуты без пароля")
    void invalidPasswordReturnsNormallyWithAttributes(CapturedOutput output) {
        DOWNSTREAM.stubPasswordResult("u-42", false);
        Map<String, Object> request =
                Map.of("clientId", "bookstore-web", "username", "u-42", "password", "wrong-secret");

        JsonNode response = body(post("/demo/login/first-factor", request, 401));

        assertThat(response.get("status").asString()).isEqualTo("INVALID_CREDENTIALS");
        assertThat(response.get("sessionId").isNull()).isTrue();
        assertThat(attributes("/demo/login/first-factor"))
                .containsEntry("user_id", "u-42")
                .containsEntry("client_id", "bookstore-web")
                .containsEntry("auth.factor", "PASSWORD")
                .doesNotContainKey("idp.auth_session_id");
        assertNoSecrets("wrong-secret");
        assertThat(output.getAll()).doesNotContain("wrong-secret");
    }

    @Test
    @DisplayName("Неверный OTP сохраняет сессию для повтора и не раскрывает код или OTP")
    void invalidOtpKeepsSessionAndHasTypedAttempt(CapturedOutput output) {
        LoginWorkflowBuilder.LoginWorkflow workflow = workflows.existingScenario();
        String sessionId = body(post("/demo/login/first-factor", workflow.firstFactorRequest(), 200))
                .get("sessionId")
                .asString();
        DOWNSTREAM.stubOtpResult("u-42", false);

        JsonNode rejected = body(
                post("/demo/login/second-factor", Map.of("sessionId", sessionId, "otp", "000000", "attempt", 2), 401));

        assertThat(rejected.get("status").asString()).isEqualTo("INVALID_OTP");
        assertThat(attributes("/demo/login/second-factor"))
                .containsEntry("idp.auth_session_id", sessionId)
                .containsEntry("user_id", "u-42")
                .containsEntry("client_id", "bookstore-web")
                .containsEntry("auth.factor", "SMS")
                .containsEntry("otp.attempt", 2L)
                .doesNotContainKey("oauth.authorization_code");
        assertNoSecrets("000000");
        assertThat(output.getAll()).doesNotContain("000000");

        DOWNSTREAM.reset();
        JsonNode accepted = body(
                post("/demo/login/second-factor", Map.of("sessionId", sessionId, "otp", "123456", "attempt", 3), 200));
        assertThat(accepted.get("status").asString()).isEqualTo("CODE_ISSUED");
        assertThat(accepted.get("authorizationCode").asString()).isNotBlank();
    }

    @Test
    @DisplayName("Неизвестная или вытесненная сессия возвращает 400 после нормального результата")
    void unknownSessionHasCorrelationAndAttempt() {
        JsonNode response = body(post(
                "/demo/login/second-factor", Map.of("sessionId", "as-expired", "otp", "654321", "attempt", 4), 400));

        assertThat(response.get("status").asString()).isEqualTo("INVALID_SESSION");
        assertThat(attributes("/demo/login/second-factor"))
                .containsEntry("idp.auth_session_id", "as-expired")
                .containsEntry("auth.factor", "SMS")
                .containsEntry("otp.attempt", 4L)
                .doesNotContainKey("user_id")
                .doesNotContainKey("client_id")
                .doesNotContainKey("oauth.authorization_code");
        assertThat(DOWNSTREAM.accountRequests()).isEmpty();
    }

    @Test
    @DisplayName("Сессии и хеши кодов ограничены тысячей записей и вытесняют старые значения")
    void loginStateIsBounded() {
        for (int index = 0; index <= 1_000; index++) {
            state.saveSession("bounded-session-" + index, new IdpLoginState.SessionState("u-42", "bookstore-web"));
            state.saveAuthorizationCode(
                    "bounded-hash-" + index, new IdpLoginState.AuthorizationCodeState("u-42", "bookstore-web"));
        }

        assertThat(state.session("bounded-session-0")).isNull();
        assertThat(state.session("bounded-session-1")).isNotNull();
        assertThat(state.session("bounded-session-1000")).isNotNull();
        assertThat(state.consumeAuthorizationCode("bounded-hash-0", "bookstore-web"))
                .isNull();
        assertThat(state.consumeAuthorizationCode("bounded-hash-1", "bookstore-web"))
                .isNotNull();
        assertThat(state.consumeAuthorizationCode("bounded-hash-1000", "bookstore-web"))
                .isNotNull();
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

    private Map<String, Object> attributes(String path) {
        SpanData span = await().atMost(Duration.ofSeconds(5)).until(() -> serverSpan(path), value -> value != null);
        return span.getAttributes().asMap().entrySet().stream()
                .collect(java.util.stream.Collectors.toMap(
                        entry -> entry.getKey().getKey(), Map.Entry::getValue));
    }

    private SpanData serverSpan(String path) {
        return spanCapture.finishedSpans().stream()
                .filter(span -> span.getKind() == SpanKind.SERVER)
                .filter(span -> path.equals(span.getAttributes().get(AttributeKey.stringKey("uri")))
                        || span.getName().contains(path))
                .findFirst()
                .orElse(null);
    }

    private void assertNoSecrets(String... secrets) {
        List<String> values = spanCapture.finishedSpans().stream()
                .flatMap(span -> span.getAttributes().asMap().values().stream())
                .map(String::valueOf)
                .toList();
        assertThat(values).noneMatch(value -> List.of(secrets).stream().anyMatch(value::contains));
    }
}
