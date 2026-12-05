package ru.aasmc.opentelemetrydemo.idp;

import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import ru.aasmc.tracing.starter.TraceAttribute;
import ru.aasmc.tracing.starter.TraceAttributes;

@Service
public class IdpLoginService {

    private final IdpLoginState state;
    private final AccountClient accountClient;
    private final AuditClient auditClient;

    public IdpLoginService(IdpLoginState state, AccountClient accountClient, AuditClient auditClient) {
        this.state = state;
        this.accountClient = accountClient;
        this.auditClient = auditClient;
    }

    public enum Factor {
        PASSWORD,
        SMS
    }

    public enum FirstFactorStatus {
        SESSION_ISSUED,
        INVALID_CREDENTIALS
    }

    public enum SecondFactorStatus {
        CODE_ISSUED,
        INVALID_SESSION,
        INVALID_OTP
    }

    public enum TokenStatus {
        TOKEN_ISSUED,
        INVALID_AUTHORIZATION_CODE
    }

    /** @param sessionId идентификатор сессии; {@code null}, если пароль не подтверждён. */
    public record FirstFactorResult(
            String userId, Factor factor, @Nullable String sessionId, FirstFactorStatus status) {
        public FirstFactorResult {
            Objects.requireNonNull(userId, "userId is required");
            Objects.requireNonNull(factor, "factor is required");
            Objects.requireNonNull(status, "status is required");
        }
    }

    /**
     * @param userId идентификатор пользователя; {@code null}, если сессия неизвестна
     * @param authorizationCode код авторизации; {@code null}, если второй фактор не подтверждён
     * @param clientId идентификатор клиента; {@code null}, если сессия неизвестна
     */
    public record SecondFactorResult(
            @Nullable String userId,
            Factor factor,
            @Nullable String authorizationCode,
            SecondFactorStatus status,
            @Nullable String clientId) {
        public SecondFactorResult {
            Objects.requireNonNull(factor, "factor is required");
            Objects.requireNonNull(status, "status is required");
        }
    }

    /**
     * @param accessToken выпущенный токен; {@code null}, если код отклонён
     * @param userId идентификатор пользователя; {@code null}, если код неизвестен или уже использован
     */
    public record TokenResult(
            @Nullable String accessToken,
            TokenStatus status,
            @Nullable String userId) {
        public TokenResult {
            Objects.requireNonNull(status, "status is required");
        }
    }

    @TraceAttributes({
        @TraceAttribute(key = "client_id", value = "#clientId"),
        @TraceAttribute(key = "user_id", value = "userId"),
        @TraceAttribute(key = "auth.factor", value = "factor"),
        @TraceAttribute(key = "idp.auth_session_id", value = "sessionId")
    })
    public FirstFactorResult firstFactor(String clientId, String username, String password) {
        String sessionId = "as-" + UUID.randomUUID();
        AccountClient.VerificationResult verification = accountClient.verifyPassword(
                new AccountClient.PasswordVerificationRequest(clientId, sessionId, username, password));
        if (!verification.verified()) {
            return new FirstFactorResult(
                    verification.userId(), Factor.PASSWORD, null, FirstFactorStatus.INVALID_CREDENTIALS);
        }
        state.saveSession(sessionId, new IdpLoginState.SessionState(verification.userId(), clientId));
        return new FirstFactorResult(
                verification.userId(), Factor.PASSWORD, sessionId, FirstFactorStatus.SESSION_ISSUED);
    }

    @TraceAttributes({
        @TraceAttribute(key = "idp.auth_session_id", value = "#sessionId"),
        @TraceAttribute(key = "user_id", value = "userId"),
        @TraceAttribute(key = "client_id", value = "clientId"),
        @TraceAttribute(key = "auth.factor", value = "factor"),
        @TraceAttribute(
                key = "oauth.authorization_code",
                value =
                        "authorizationCode == null ? null : T(ru.aasmc.opentelemetrydemo.idp.Hashes).sha256(authorizationCode)"),
        @TraceAttribute(key = "otp.attempt", value = "#attempt", searchable = false)
    })
    public SecondFactorResult secondFactor(String sessionId, String otp, int attempt) {
        IdpLoginState.SessionState session = state.session(sessionId);
        if (session == null) {
            return invalidSession();
        }
        synchronized (session.monitor()) {
            if (state.session(sessionId) != session) {
                return invalidSession();
            }
            AccountClient.VerificationResult verification =
                    accountClient.verifyOtp(new AccountClient.OtpVerificationRequest(
                            session.clientId(), sessionId, session.userId(), otp, attempt));
            if (!verification.verified()) {
                return new SecondFactorResult(
                        session.userId(), Factor.SMS, null, SecondFactorStatus.INVALID_OTP, session.clientId());
            }

            state.removeSession(sessionId);
            String code = UUID.randomUUID().toString();
            String codeHash = Hashes.sha256(code);
            state.saveAuthorizationCode(
                    codeHash, new IdpLoginState.AuthorizationCodeState(session.userId(), session.clientId()));
            return new SecondFactorResult(
                    session.userId(), Factor.SMS, code, SecondFactorStatus.CODE_ISSUED, session.clientId());
        }
    }

    private static SecondFactorResult invalidSession() {
        return new SecondFactorResult(null, Factor.SMS, null, SecondFactorStatus.INVALID_SESSION, null);
    }

    @TraceAttributes({
        @TraceAttribute(key = "client_id", value = "#clientId"),
        @TraceAttribute(key = "user_id", value = "userId"),
        @TraceAttribute(
                key = "oauth.authorization_code",
                value = "T(ru.aasmc.opentelemetrydemo.idp.Hashes).sha256(#code)")
    })
    public TokenResult token(String clientId, String code) {
        String codeHash = Hashes.sha256(code);
        IdpLoginState.AuthorizationCodeState state = this.state.consumeAuthorizationCode(codeHash, clientId);
        if (state == null) {
            auditClient.recordToken(
                    new AuditClient.TokenAuditRequest("AUTHORIZATION_CODE_REJECTED", null, clientId, codeHash));
            return new TokenResult(null, TokenStatus.INVALID_AUTHORIZATION_CODE, null);
        }
        auditClient.recordToken(new AuditClient.TokenAuditRequest("TOKEN_ISSUED", state.userId(), clientId, codeHash));
        return new TokenResult("at-" + UUID.randomUUID(), TokenStatus.TOKEN_ISSUED, state.userId());
    }
}
