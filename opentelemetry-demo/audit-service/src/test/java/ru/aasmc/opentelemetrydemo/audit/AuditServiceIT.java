package ru.aasmc.opentelemetrydemo.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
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
import org.springframework.test.context.TestConstructor;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import ru.aasmc.opentelemetrydemo.testmodel.SpanCapture;
import ru.aasmc.tracing.starter.SearchableAttributeKeys;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@AutoConfigureMockMvc
@Import(SpanCapture.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("L-03: ограниченный журнал событий безопасности")
class AuditServiceIT {

    private final MockMvcTester mvc;
    private final AuditService auditService;
    private final SpanCapture spanCapture;
    private final SearchableAttributeKeys searchableKeys;

    AuditServiceIT(
            MockMvcTester mvc,
            AuditService auditService,
            SpanCapture spanCapture,
            SearchableAttributeKeys searchableKeys) {
        this.mvc = mvc;
        this.auditService = auditService;
        this.spanCapture = spanCapture;
        this.searchableKeys = searchableKeys;
    }

    @BeforeEach
    void resetSpans() {
        spanCapture.reset();
    }

    @Test
    @DisplayName("Login event сохраняется и получает точные атрибуты корреляции")
    void loginEventIsStoredAndAnnotated() {
        post(
                "/internal/audit/login-events",
                Map.of(
                        "eventType", "PASSWORD_VERIFIED",
                        "userId", "u-42",
                        "clientId", "bookstore-web",
                        "authSessionId", "as-audit-login",
                        "factor", "PASSWORD"),
                202);

        AuditService.SecurityEvent event = auditService.events().stream()
                .filter(candidate -> candidate.eventType().equals("PASSWORD_VERIFIED"))
                .findFirst()
                .orElseThrow();
        assertThat(event.userId()).isEqualTo("u-42");
        assertThat(event.clientId()).isEqualTo("bookstore-web");
        assertThat(event.correlationKey()).isEqualTo("idp.auth_session_id");
        assertThat(event.correlationValue()).isEqualTo("as-audit-login");
        assertThat(attributes("/internal/audit/login-events"))
                .containsEntry("user_id", "u-42")
                .containsEntry("client_id", "bookstore-web")
                .containsEntry("idp.auth_session_id", "as-audit-login")
                .containsEntry("auth.factor", "PASSWORD")
                .containsEntry("audit.event_type", "PASSWORD_VERIFIED");
        assertThat(searchableKeys.contains("idp.auth_session_id")).isTrue();
        assertThat(searchableKeys.contains("audit.event_type")).isTrue();
    }

    @Test
    @DisplayName("Token event хранит только SHA-256 кода и не раскрывает код или токен")
    void tokenEventContainsOnlyHashedCode(CapturedOutput output) {
        String rawCode = "raw-code-l03";
        String rawToken = "raw-token-l03";
        String codeHash = sha256(rawCode);

        post(
                "/internal/audit/token-events",
                Map.of(
                        "eventType", "TOKEN_ISSUED",
                        "userId", "u-42",
                        "clientId", "bookstore-web",
                        "authorizationCodeHash", codeHash),
                202);

        AuditService.SecurityEvent event = auditService.events().stream()
                .filter(candidate -> candidate.eventType().equals("TOKEN_ISSUED"))
                .findFirst()
                .orElseThrow();
        assertThat(event.correlationKey()).isEqualTo("oauth.authorization_code");
        assertThat(event.correlationValue()).isEqualTo(codeHash);
        assertThat(attributes("/internal/audit/token-events"))
                .containsEntry("user_id", "u-42")
                .containsEntry("client_id", "bookstore-web")
                .containsEntry("oauth.authorization_code", codeHash)
                .containsEntry("audit.event_type", "TOKEN_ISSUED");
        assertThat(searchableKeys.contains("oauth.authorization_code")).isTrue();
        assertNoSecrets(rawCode, rawToken);
        assertThat(output.getAll()).doesNotContain(rawCode, rawToken);
    }

    @Test
    @DisplayName("Снимок журнала неизменяем и не меняется от последующих событий")
    void eventSnapshotIsImmutable() {
        post("/internal/audit/login-events", loginEvent("SNAPSHOT_FIRST", "snapshot-first"), 202);
        List<AuditService.SecurityEvent> snapshot = auditService.events();
        int snapshotSize = snapshot.size();

        assertThatThrownBy(snapshot::clear).isInstanceOf(UnsupportedOperationException.class);
        post("/internal/audit/login-events", loginEvent("SNAPSHOT_SECOND", "snapshot-second"), 202);

        assertThat(snapshot).hasSize(snapshotSize);
        assertThat(auditService.events()).hasSize(snapshotSize + 1);
        assertThat(snapshot)
                .filteredOn(event -> event.eventType().startsWith("SNAPSHOT_"))
                .extracting(AuditService.SecurityEvent::eventType)
                .containsExactly("SNAPSHOT_FIRST");
    }

    @Test
    @DisplayName("Журнал хранит последнюю тысячу событий и вытесняет самые старые")
    void eventLogIsBounded() {
        for (int index = 0; index < 1_005; index++) {
            auditService.recordLogin(new AuditService.LoginEventRequest(
                    "BOUNDED", "bounded-" + index, "bookstore-web", "as-bounded-" + index, "PASSWORD"));
        }

        List<AuditService.SecurityEvent> events = auditService.events();
        assertThat(events).hasSize(1_000);
        assertThat(events.getFirst().userId()).isEqualTo("bounded-5");
        assertThat(events.getLast().userId()).isEqualTo("bounded-1004");
    }

    private static Map<String, Object> loginEvent(String eventType, String sessionId) {
        return Map.of(
                "eventType", eventType,
                "userId", "u-snapshot",
                "clientId", "bookstore-web",
                "authSessionId", sessionId,
                "factor", "PASSWORD");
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

    private static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is always available", exception);
        }
    }
}
