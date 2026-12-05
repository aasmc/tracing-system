package ru.aasmc.opentelemetrydemo.idp;

import java.util.Objects;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

public final class AccountClient {

    private final RestClient restClient;

    AccountClient(RestClient restClient) {
        this.restClient = restClient;
    }

    public VerificationResult verifyPassword(PasswordVerificationRequest request) {
        try {
            VerificationResult result = restClient
                    .post()
                    .uri("/internal/accounts/password-verifications")
                    .body(request)
                    .retrieve()
                    .body(VerificationResult.class);
            return Objects.requireNonNull(result, "account-service returned an empty password verification");
        } catch (RestClientException exception) {
            throw DownstreamHttp.translate("account-service", exception);
        }
    }

    public VerificationResult verifyOtp(OtpVerificationRequest request) {
        try {
            VerificationResult result = restClient
                    .post()
                    .uri("/internal/accounts/otp-verifications")
                    .body(request)
                    .retrieve()
                    .body(VerificationResult.class);
            return Objects.requireNonNull(result, "account-service returned an empty OTP verification");
        } catch (RestClientException exception) {
            throw DownstreamHttp.translate("account-service", exception);
        }
    }

    public record PasswordVerificationRequest(String clientId, String sessionId, String username, String password) {}

    public record OtpVerificationRequest(String clientId, String sessionId, String userId, String otp, int attempt) {}

    public record VerificationResult(String userId, boolean verified) {}
}
