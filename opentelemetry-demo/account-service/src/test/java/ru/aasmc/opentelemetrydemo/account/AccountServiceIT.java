package ru.aasmc.opentelemetrydemo.account;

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
import ru.aasmc.opentelemetrydemo.testmodel.AuditStub;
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
@DisplayName("L-02: детерминированные аккаунты и проверка факторов")
class AccountServiceIT {

    private static final AuditStub AUDIT = new AuditStub().start();

    private final MockMvcTester mvc;
    private final SpanCapture spanCapture;
    private final SearchableAttributeKeys searchableKeys;
    private final SyntheticUsers users = new SyntheticUsers();

    AccountServiceIT(MockMvcTester mvc, SpanCapture spanCapture, SearchableAttributeKeys searchableKeys) {
        this.mvc = mvc;
        this.spanCapture = spanCapture;
        this.searchableKeys = searchableKeys;
    }

    @DynamicPropertySource
    static void downstreamProperties(DynamicPropertyRegistry registry) {
        registry.add("account.downstream.audit.base-url", () -> AUDIT.baseUrl().toString());
    }

    @AfterAll
    static void stopDownstream() {
        AUDIT.close();
    }

    @BeforeEach
    void resetFixtures() {
        spanCapture.reset();
        AUDIT.reset();
    }

    @Test
    @DisplayName("Детерминированный пользователь проходит парольную проверку с точными атрибутами")
    void validPasswordReturnsTypedResultAndAnnotations(CapturedOutput output) {
        SyntheticUsers.SyntheticUser user = users.users().getFirst();
        Map<String, Object> request = passwordRequest(user.username(), user.password(), "as-account-valid");

        JsonNode response = body(post("/internal/accounts/password-verifications", request, 200));

        assertThat(response.get("userId").asString()).isEqualTo(user.username());
        assertThat(response.get("verified").asBoolean()).isTrue();
        assertThat(attributes("/internal/accounts/password-verifications"))
                .containsEntry("user_id", user.username())
                .containsEntry("client_id", "bookstore-web")
                .containsEntry("idp.auth_session_id", "as-account-valid")
                .containsEntry("auth.factor", "PASSWORD");
        assertThat(searchableKeys.contains("user_id")).isTrue();
        assertThat(searchableKeys.contains("client_id")).isTrue();
        assertThat(searchableKeys.contains("idp.auth_session_id")).isTrue();
        assertThat(searchableKeys.contains("auth.factor")).isTrue();
        assertNoSecrets(user.password());
        assertThat(output.getAll()).doesNotContain(user.password());
    }

    @Test
    @DisplayName("Неверный пароль — нормальный типизированный результат без утечки пароля")
    void invalidPasswordReturnsFalseNormally(CapturedOutput output) {
        Map<String, Object> request = passwordRequest("u-42", "wrong-account-secret", "as-account-invalid");

        JsonNode response = body(post("/internal/accounts/password-verifications", request, 200));

        assertThat(response.get("userId").asString()).isEqualTo("u-42");
        assertThat(response.get("verified").asBoolean()).isFalse();
        assertThat(attributes("/internal/accounts/password-verifications"))
                .containsEntry("user_id", "u-42")
                .containsEntry("client_id", "bookstore-web")
                .containsEntry("idp.auth_session_id", "as-account-invalid")
                .containsEntry("auth.factor", "PASSWORD");
        assertNoSecrets("wrong-account-secret");
        assertThat(output.getAll()).doesNotContain("wrong-account-secret");
    }

    @Test
    @DisplayName("Верный OTP имеет строковый фактор SMS и целочисленную попытку")
    void validOtpReturnsTypedResultAndAnnotations(CapturedOutput output) {
        SyntheticUsers.SyntheticUser user = users.users().getFirst();
        Map<String, Object> request = otpRequest(user.username(), user.otp(), 1);

        JsonNode response = body(post("/internal/accounts/otp-verifications", request, 200));

        assertThat(response.get("userId").asString()).isEqualTo(user.username());
        assertThat(response.get("verified").asBoolean()).isTrue();
        assertThat(attributes("/internal/accounts/otp-verifications"))
                .containsEntry("user_id", user.username())
                .containsEntry("client_id", "bookstore-web")
                .containsEntry("idp.auth_session_id", "as-otp")
                .containsEntry("auth.factor", "SMS")
                .containsEntry("otp.attempt", 1L);
        assertThat(searchableKeys.contains("otp.attempt")).isFalse();
        assertNoSecrets(user.otp());
        assertThat(output.getAll()).doesNotContain(user.otp());
    }

    @Test
    @DisplayName("Неверный OTP возвращает false после аннотированного метода и не попадает в трейс")
    void invalidOtpReturnsFalseNormally(CapturedOutput output) {
        Map<String, Object> request = otpRequest("u-42", "999999", 7);

        JsonNode response = body(post("/internal/accounts/otp-verifications", request, 200));

        assertThat(response.get("userId").asString()).isEqualTo("u-42");
        assertThat(response.get("verified").asBoolean()).isFalse();
        assertThat(attributes("/internal/accounts/otp-verifications"))
                .containsEntry("user_id", "u-42")
                .containsEntry("client_id", "bookstore-web")
                .containsEntry("idp.auth_session_id", "as-otp")
                .containsEntry("auth.factor", "SMS")
                .containsEntry("otp.attempt", 7L);
        assertNoSecrets("999999");
        assertThat(output.getAll()).doesNotContain("999999");
    }

    private static Map<String, Object> passwordRequest(String username, String password, String sessionId) {
        return Map.of("clientId", "bookstore-web", "sessionId", sessionId, "username", username, "password", password);
    }

    private static Map<String, Object> otpRequest(String userId, String otp, int attempt) {
        return Map.of(
                "clientId", "bookstore-web",
                "sessionId", "as-otp",
                "userId", userId,
                "otp", otp,
                "attempt", attempt);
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
