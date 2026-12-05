package ru.aasmc.opentelemetrydemo.testmodel;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;

import com.github.tomakehurst.wiremock.WireMockServer;
import java.net.URI;
import java.time.Duration;
import java.util.List;

public final class AuditStub implements AutoCloseable {

    private final WireMockServer audit = new WireMockServer(options().dynamicPort());

    public AuditStub start() {
        audit.start();
        return this;
    }

    public void reset() {
        audit.resetAll();
        audit.stubFor(post(urlPathEqualTo("/internal/audit/login-events"))
                .willReturn(aResponse().withStatus(202)));
        audit.stubFor(post(urlPathEqualTo("/internal/audit/token-events"))
                .willReturn(aResponse().withStatus(202)));
    }

    public void stubLoginDelay(Duration delay) {
        audit.stubFor(post(urlPathEqualTo("/internal/audit/login-events"))
                .atPriority(1)
                .willReturn(aResponse().withStatus(202).withFixedDelay(Math.toIntExact(delay.toMillis()))));
    }

    public void stubLoginStatus(int status) {
        audit.stubFor(post(urlPathEqualTo("/internal/audit/login-events"))
                .atPriority(1)
                .willReturn(aResponse().withStatus(status)));
    }

    public URI baseUrl() {
        return URI.create(audit.baseUrl());
    }

    public List<CapturedRequest> requests() {
        return audit.getAllServeEvents().stream()
                .map(event -> new CapturedRequest(
                        event.getRequest().getUrl(), event.getRequest().getHeader("traceparent")))
                .toList()
                .reversed();
    }

    @Override
    public void close() {
        audit.stop();
    }

    public record CapturedRequest(String path, String traceparent) {}
}
