package ru.aasmc.opentelemetrydemo.account;

import java.util.Objects;
import org.springframework.stereotype.Service;
import ru.aasmc.tracing.starter.TraceAttribute;
import ru.aasmc.tracing.starter.TraceAttributes;

@Service
public class AccountService {

    private final SyntheticAccountCatalog accounts;
    private final AuditClient auditClient;

    public AccountService(SyntheticAccountCatalog accounts, AuditClient auditClient) {
        this.accounts = accounts;
        this.auditClient = auditClient;
    }

    public record PasswordVerificationRequest(String clientId, String sessionId, String username, String password) {
        public PasswordVerificationRequest {
            clientId = required(clientId, "clientId");
            sessionId = required(sessionId, "sessionId");
            username = required(username, "username");
            password = required(password, "password");
        }
    }

    public record OtpVerificationRequest(String clientId, String sessionId, String userId, String otp, int attempt) {
        public OtpVerificationRequest {
            clientId = required(clientId, "clientId");
            sessionId = required(sessionId, "sessionId");
            userId = required(userId, "userId");
            otp = required(otp, "otp");
            if (attempt < 1) {
                throw new IllegalArgumentException("attempt must be positive");
            }
        }
    }

    public record VerificationResult(String userId, boolean verified) {
        public VerificationResult {
            Objects.requireNonNull(userId, "userId is required");
        }
    }

    @TraceAttributes({
        @TraceAttribute(key = "user_id", value = "userId"),
        @TraceAttribute(key = "client_id", value = "#request.clientId"),
        @TraceAttribute(key = "idp.auth_session_id", value = "#request.sessionId"),
        @TraceAttribute(key = "auth.factor", value = "'PASSWORD'")
    })
    public VerificationResult verifyPassword(PasswordVerificationRequest request) {
        SyntheticAccountCatalog.PasswordCheck check = accounts.checkPassword(request.username(), request.password());
        auditClient.recordLogin(new AuditClient.LoginAuditRequest(
                check.verified() ? "PASSWORD_VERIFIED" : "PASSWORD_REJECTED",
                check.userId(),
                request.clientId(),
                request.sessionId(),
                "PASSWORD"));
        return new VerificationResult(check.userId(), check.verified());
    }

    @TraceAttributes({
        @TraceAttribute(key = "user_id", value = "userId"),
        @TraceAttribute(key = "client_id", value = "#request.clientId"),
        @TraceAttribute(key = "idp.auth_session_id", value = "#request.sessionId"),
        @TraceAttribute(key = "auth.factor", value = "'SMS'"),
        @TraceAttribute(key = "otp.attempt", value = "#request.attempt", searchable = false)
    })
    public VerificationResult verifyOtp(OtpVerificationRequest request) {
        boolean verified = accounts.checkOtp(request.userId(), request.otp());
        auditClient.recordLogin(new AuditClient.LoginAuditRequest(
                verified ? "OTP_VERIFIED" : "OTP_REJECTED",
                request.userId(),
                request.clientId(),
                request.sessionId(),
                "SMS"));
        return new VerificationResult(request.userId(), verified);
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
