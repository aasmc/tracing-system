package ru.aasmc.opentelemetrydemo.idp;

import org.jspecify.annotations.Nullable;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

public final class AuditClient {

    private final RestClient restClient;

    AuditClient(RestClient restClient) {
        this.restClient = restClient;
    }

    public void recordToken(TokenAuditRequest request) {
        try {
            restClient
                    .post()
                    .uri("/internal/audit/token-events")
                    .body(request)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException exception) {
            throw DownstreamHttp.translate("audit-service", exception);
        }
    }

    /** @param userId идентификатор пользователя; {@code null}, если код уже не связан с пользователем. */
    public record TokenAuditRequest(
            String eventType, @Nullable String userId, String clientId, String authorizationCodeHash) {}
}
