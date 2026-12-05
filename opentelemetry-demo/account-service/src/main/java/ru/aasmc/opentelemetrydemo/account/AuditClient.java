package ru.aasmc.opentelemetrydemo.account;

import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

public final class AuditClient {

    private final RestClient restClient;

    AuditClient(RestClient restClient) {
        this.restClient = restClient;
    }

    public void recordLogin(LoginAuditRequest request) {
        try {
            restClient
                    .post()
                    .uri("/internal/audit/login-events")
                    .body(request)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException exception) {
            throw DownstreamHttp.translate("audit-service", exception);
        }
    }

    public record LoginAuditRequest(
            String eventType, String userId, String clientId, String authSessionId, String factor) {}
}
