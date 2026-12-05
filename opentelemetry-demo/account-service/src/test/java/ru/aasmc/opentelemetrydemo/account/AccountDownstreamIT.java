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
import org.springframework.boot.test.context.SpringBootTest;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@AutoConfigureMockMvc
@Import(SpanCapture.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@DisplayName("L-05: propagation и ошибки downstream account")
class AccountDownstreamIT {

    private static final AuditStub AUDIT = new AuditStub().start();

    private final MockMvcTester mvc;
    private final SpanCapture spanCapture;

    AccountDownstreamIT(MockMvcTester mvc, SpanCapture spanCapture) {
        this.mvc = mvc;
        this.spanCapture = spanCapture;
    }

    @DynamicPropertySource
    static void downstreamProperties(DynamicPropertyRegistry registry) {
        registry.add("account.downstream.audit.base-url", () -> AUDIT.baseUrl().toString());
        registry.add("account.downstream.audit.read-timeout", () -> "150ms");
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
    @DisplayName("Account передаёт в audit traceparent своего текущего серверного трейса")
    void auditReceivesCurrentAccountTrace() {
        post(
                "/internal/accounts/password-verifications",
                Map.of(
                        "clientId", "bookstore-web",
                        "sessionId", "as-account-trace",
                        "username", "u-42",
                        "password", "secret"),
                200);
        post(
                "/internal/accounts/otp-verifications",
                Map.of(
                        "clientId", "bookstore-web",
                        "sessionId", "as-account-trace",
                        "userId", "u-42",
                        "otp", "123456",
                        "attempt", 1),
                200);

        SpanData password = serverSpan("/internal/accounts/password-verifications");
        SpanData otp = serverSpan("/internal/accounts/otp-verifications");
        List<AuditStub.CapturedRequest> requests = AUDIT.requests();
        assertThat(requests).hasSize(2);
        assertThat(requests).allMatch(request -> request.path().equals("/internal/audit/login-events"));
        assertThat(traceId(requests.get(0).traceparent())).isEqualTo(password.getTraceId());
        assertThat(traceId(requests.get(1).traceparent())).isEqualTo(otp.getTraceId());
    }

    @Test
    @DisplayName("Таймаут audit преобразуется в настроенный ответ 504")
    void delayedAuditReturnsGatewayTimeout() {
        AUDIT.stubLoginDelay(Duration.ofMillis(500));

        JsonNode response = body(post(
                "/internal/accounts/password-verifications",
                Map.of(
                        "clientId", "bookstore-web",
                        "sessionId", "as-timeout",
                        "username", "u-42",
                        "password", "secret"),
                504));

        assertThat(response.get("code").asString()).isEqualTo("DOWNSTREAM_CALL_FAILED");
        assertThat(response.get("service").asString()).isEqualTo("audit-service");
    }

    @Test
    @DisplayName("Ошибка audit преобразуется в ответ 502")
    void auditErrorReturnsBadGateway() {
        AUDIT.stubLoginStatus(503);

        JsonNode response = body(post(
                "/internal/accounts/password-verifications",
                Map.of(
                        "clientId", "bookstore-web",
                        "sessionId", "as-error",
                        "username", "u-42",
                        "password", "secret"),
                502));

        assertThat(response.get("code").asString()).isEqualTo("DOWNSTREAM_CALL_FAILED");
        assertThat(response.get("service").asString()).isEqualTo("audit-service");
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
