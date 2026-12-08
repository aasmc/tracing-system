package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsMetricType;
import ru.aasmc.tracing.collector.domain.analytics.AnalyticsWidget;
import ru.aasmc.tracing.collector.persistence.AnalyticsWidgetRepository;
import ru.aasmc.tracing.testinfra.TestJwtIssuer;
import ru.aasmc.tracing.testinfra.TestRoles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@QueryApiIT(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"tcs.query.statement-timeout=500ms", "tc.test.opensearch-timeout=true"})
@AutoConfigureTestRestTemplate
class AnalyticsTimeoutIT {

    private final TestRestTemplate rest;
    private final TestJwtIssuer issuer;
    private final ObjectMapper mapper;
    private final AnalyticsWidgetRepository widgets;
    private @Nullable UUID widgetId;

    AnalyticsTimeoutIT(
            TestRestTemplate rest, TestJwtIssuer issuer, ObjectMapper mapper, AnalyticsWidgetRepository widgets) {
        this.rest = rest;
        this.issuer = issuer;
        this.mapper = mapper;
        this.widgets = widgets;
    }

    @BeforeEach
    void widget() {
        Instant now = Instant.now();
        AnalyticsWidget widget = new AnalyticsWidget(
                UUID.randomUUID(), "timeout", AnalyticsMetricType.TRACES, null, null, 0, true, 1, now, now, List.of());
        widgets.insert(widget);
        widgetId = widget.id();
        TestRoles.asQuery();
    }

    @AfterEach
    void cleanUp() {
        TestRoles.clear();
        if (widgetId != null) {
            widgets.delete(widgetId, 1);
        }
    }

    @Test
    @DisplayName("таймаут OpenSearch analytics возвращает 503 и подсказку сузить окно")
    void analyticsTimeout() {
        TimeoutOpenSearchClient.timeoutSearches();
        try {
            ResponseEntity<String> response = get("/api/v2/analytics");
            assertTimeout(response);
        } finally {
            TimeoutOpenSearchClient.reset();
        }
    }

    @Test
    @DisplayName("таймаут OpenSearch important operations возвращает 503 с ProblemDetail")
    void importantOperationsTimeout() {
        TimeoutOpenSearchClient.timeoutSearches();
        try {
            ResponseEntity<String> response = get("/api/v2/important-operations");
            assertTimeout(response);
        } finally {
            TimeoutOpenSearchClient.reset();
        }
    }

    private ResponseEntity<String> get(String path) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(issuer.reader());
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
    }

    private void assertTimeout(ResponseEntity<String> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        JsonNode problem = mapper.readTree(response.getBody());
        assertThat(problem.get("code").asString()).isEqualTo("QUERY_TIMEOUT");
        assertThat(problem.get("detail").asString()).contains("narrow the time range");
    }
}
