package ru.aasmc.opentelemetrydemo.testmodel;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;

import com.github.tomakehurst.wiremock.WireMockServer;
import java.net.URI;
import java.time.Duration;
import java.util.List;

public final class AccountAuditStubs implements AutoCloseable {

    private final WireMockServer account = new WireMockServer(options().dynamicPort());
    private final WireMockServer audit = new WireMockServer(options().dynamicPort());
    private final SyntheticUsers users;

    public AccountAuditStubs(SyntheticUsers users) {
        this.users = users;
    }

    public AccountAuditStubs start() {
        account.start();
        audit.start();
        return this;
    }

    public void reset() {
        account.resetAll();
        audit.resetAll();
        users.users().forEach(this::stubSuccessfulVerification);
        stubSuccessfulVerification(users.existingScenario());
        audit.stubFor(post(urlPathEqualTo("/internal/audit/login-events"))
                .willReturn(aResponse().withStatus(202)));
        audit.stubFor(post(urlPathEqualTo("/internal/audit/token-events"))
                .willReturn(aResponse().withStatus(202)));
    }

    public void stubPasswordDelay(Duration delay) {
        account.stubFor(post(urlPathEqualTo("/internal/accounts/password-verifications"))
                .atPriority(1)
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"userId\":\"u-42\",\"verified\":true}")
                        .withFixedDelay(Math.toIntExact(delay.toMillis()))));
    }

    public void stubOtpDelay(Duration delay) {
        account.stubFor(post(urlPathEqualTo("/internal/accounts/otp-verifications"))
                .atPriority(1)
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"userId\":\"u-42\",\"verified\":true}")
                        .withFixedDelay(Math.toIntExact(delay.toMillis()))));
    }

    public void stubPasswordResult(String userId, boolean verified) {
        account.stubFor(post(urlPathEqualTo("/internal/accounts/password-verifications"))
                .atPriority(1)
                .withRequestBody(matchingJsonPath("$.username", equalTo(userId)))
                .willReturn(okJson("{\"userId\":\"%s\",\"verified\":%s}".formatted(userId, verified))));
    }

    public void stubOtpResult(String userId, boolean verified) {
        account.stubFor(post(urlPathEqualTo("/internal/accounts/otp-verifications"))
                .atPriority(1)
                .withRequestBody(matchingJsonPath("$.userId", equalTo(userId)))
                .willReturn(okJson("{\"userId\":\"%s\",\"verified\":%s}".formatted(userId, verified))));
    }

    public void stubPasswordStatus(int status) {
        account.stubFor(post(urlPathEqualTo("/internal/accounts/password-verifications"))
                .atPriority(1)
                .willReturn(aResponse().withStatus(status)));
    }

    public void stubTokenStatus(int status) {
        audit.stubFor(post(urlPathEqualTo("/internal/audit/token-events"))
                .atPriority(1)
                .willReturn(aResponse().withStatus(status)));
    }

    private void stubSuccessfulVerification(SyntheticUsers.SyntheticUser user) {
        String response = "{\"userId\":\"%s\",\"verified\":true}".formatted(user.username());
        account.stubFor(post(urlPathEqualTo("/internal/accounts/password-verifications"))
                .withRequestBody(matchingJsonPath("$.username", equalTo(user.username())))
                .willReturn(okJson(response)));
        account.stubFor(post(urlPathEqualTo("/internal/accounts/otp-verifications"))
                .withRequestBody(matchingJsonPath("$.userId", equalTo(user.username())))
                .willReturn(okJson(response)));
    }

    public URI accountBaseUrl() {
        return URI.create(account.baseUrl());
    }

    public URI auditBaseUrl() {
        return URI.create(audit.baseUrl());
    }

    public List<String> accountTraceparents() {
        return traceparents(account);
    }

    public List<String> auditTraceparents() {
        return traceparents(audit);
    }

    public List<CapturedRequest> accountRequests() {
        return requests(account);
    }

    public List<CapturedRequest> auditRequests() {
        return requests(audit);
    }

    private static List<CapturedRequest> requests(WireMockServer server) {
        return server.getAllServeEvents().stream()
                .map(event -> new CapturedRequest(
                        event.getRequest().getUrl(),
                        event.getRequest().getHeader("traceparent"),
                        event.getRequest().getBodyAsString()))
                .toList()
                .reversed();
    }

    private static List<String> traceparents(WireMockServer server) {
        return server.getAllServeEvents().stream()
                .map(event -> event.getRequest().getHeader("traceparent"))
                .filter(header -> header != null && !header.isBlank())
                .toList();
    }

    @Override
    public void close() {
        account.stop();
        audit.stop();
    }

    public record CapturedRequest(String path, String traceparent, String body) {}
}
