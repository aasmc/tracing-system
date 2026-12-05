package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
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
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder;
import ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder;
import ru.aasmc.tracing.testinfra.TestIds;
import ru.aasmc.tracing.testinfra.TestJwtIssuer;
import ru.aasmc.tracing.testinfra.TestRoles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@QueryApiIT(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
class SettingsControllerIT {

    private static final Instant DAY = Instant.parse("2036-09-01T10:00:00Z");

    private final TestRestTemplate rest;
    private final TestJwtIssuer issuer;
    private final ObjectMapper mapper;
    private final SpanBatchWriter writer;
    private final PartitionRepository partitions;
    private final NamedParameterJdbcTemplate jdbc;
    private final String prefix = TestIds.name("a2-http");
    private final String indexedKey = TestIds.name("a2-http-key");

    SettingsControllerIT(
            TestRestTemplate rest,
            TestJwtIssuer issuer,
            ObjectMapper mapper,
            SpanBatchWriter writer,
            PartitionRepository partitions,
            NamedParameterJdbcTemplate jdbc) {
        this.rest = rest;
        this.issuer = issuer;
        this.mapper = mapper;
        this.writer = writer;
        this.partitions = partitions;
        this.jdbc = jdbc;
    }

    @BeforeEach
    void seedIndexedKey() {
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(2)), Duration.ofMinutes(10));
        writer.write(IngestBatchBuilder.aBatch()
                .receivedAt(DAY.plus(Duration.ofMinutes(35)))
                .searchableKeys(indexedKey)
                .span(
                        SpanBuilder.aSpan()
                                .traceId(TestTraces.traceId())
                                .spanId(TestTraces.spanId().toHex())
                                .start(DAY.plus(Duration.ofMinutes(30)))
                                .attributes(AttributesBuilder.attributes()
                                        .put(indexedKey, "one")
                                        .build())
                                .build(),
                        "settings-http-test")
                .build());
        TestRoles.asQuery();
    }

    @AfterEach
    void cleanUp() {
        TestRoles.clear();
        jdbc.update("DELETE FROM tc.analytics_widget WHERE name LIKE :prefix", Map.of("prefix", prefix + "%"));
        jdbc.update("DELETE FROM tc.important_rule WHERE name LIKE :prefix", Map.of("prefix", prefix + "%"));
    }

    @Test
    @DisplayName("options отдаёт читателю все обычные и важные окна в ISO-8601")
    void given_reader_when_options_then_isoDefaults() {
        ResponseEntity<String> response = exchange("/api/v2/analytics/options", HttpMethod.GET, issuer.reader(), null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode body = mapper.readTree(response.getBody());
        assertThat(body.get("defaultWindow").asString()).isEqualTo("PT1H");
        assertThat(body.get("importantDefaultWindow").asString()).isEqualTo("PT24H");
        assertThat(body.get("importantMaxWindow").asString()).isEqualTo("PT168H");
        assertThat(body.get("windowPresets")).hasSize(5);
    }

    @Test
    @DisplayName("администратор выполняет CRUD виджета, а stale version и not found дают 409 и 404")
    void given_adminAndReader_when_widgetCrud_then_versionsAndProblemDetails() {
        ResponseEntity<String> created =
                exchange("/api/v2/analytics/widgets", HttpMethod.POST, issuer.admin(), """
                {"name":"%s-widget","metricType":"TRACES","definitionName":null,"groupByKey":null,
                 "position":0,"enabled":true,"criteria":[]}
                """.formatted(prefix));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode widget = mapper.readTree(created.getBody());
        String id = widget.get("id").asString();
        assertThat(widget.get("version").asLong()).isEqualTo(1);

        ResponseEntity<String> listed = exchange("/api/v2/analytics/widgets", HttpMethod.GET, issuer.reader(), null);
        assertThat(listed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listed.getBody()).contains(id);

        String update = """
                {"name":"%s-widget-updated","metricType":"TRACES","definitionName":null,"groupByKey":null,
                 "position":1,"enabled":false,"version":%d,"criteria":[]}
                """;
        ResponseEntity<String> updated = exchange(
                "/api/v2/analytics/widgets/" + id, HttpMethod.PUT, issuer.admin(), update.formatted(prefix, 1));
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(updated.getBody()).get("version").asLong()).isEqualTo(2);

        ResponseEntity<String> stale = exchange(
                "/api/v2/analytics/widgets/" + id, HttpMethod.PUT, issuer.admin(), update.formatted(prefix, 1));
        assertProblem(stale, HttpStatus.CONFLICT, "SETTINGS_VERSION_CONFLICT");
        ResponseEntity<String> staleDelete =
                exchange("/api/v2/analytics/widgets/" + id + "?version=1", HttpMethod.DELETE, issuer.admin(), null);
        assertProblem(staleDelete, HttpStatus.CONFLICT, "SETTINGS_VERSION_CONFLICT");

        ResponseEntity<String> readerDelete =
                exchange("/api/v2/analytics/widgets/" + id + "?version=2", HttpMethod.DELETE, issuer.reader(), null);
        assertThat(readerDelete.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<String> deleted =
                exchange("/api/v2/analytics/widgets/" + id + "?version=2", HttpMethod.DELETE, issuer.admin(), null);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        ResponseEntity<String> missing = exchange(
                "/api/v2/analytics/widgets/" + id, HttpMethod.PUT, issuer.admin(), update.formatted(prefix, 2));
        assertProblem(missing, HttpStatus.NOT_FOUND, "WIDGET_NOT_FOUND");
    }

    @Test
    @DisplayName("администратор создаёт, меняет и удаляет правило с критериями и сроком ISO-8601")
    void given_admin_when_ruleCrud_then_orderedCriteriaAndRetention() {
        ResponseEntity<String> created = exchange(
                "/api/v2/important-rules",
                HttpMethod.POST,
                issuer.admin(),
                ruleCreateBody(prefix + "-rule", 24, "one", "two"));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode rule = mapper.readTree(created.getBody());
        String id = rule.get("id").asString();
        assertThat(rule.get("retention").asString()).isEqualTo("PT24H");
        assertThat(rule.get("criteria")).hasSize(2);

        ResponseEntity<String> updated = exchange(
                "/api/v2/important-rules/" + id,
                HttpMethod.PUT,
                issuer.admin(),
                ruleUpdateBody(prefix + "-rule", 48, 1, "two", "one"));
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode updatedRule = mapper.readTree(updated.getBody());
        assertThat(updatedRule.get("version").asLong()).isEqualTo(2);
        assertThat(updatedRule.get("retention").asString()).isEqualTo("PT48H");
        assertThat(updatedRule.get("criteria").get(0).get("value").asString()).isEqualTo("two");

        ResponseEntity<String> deleted =
                exchange("/api/v2/important-rules/" + id + "?version=2", HttpMethod.DELETE, issuer.admin(), null);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        ResponseEntity<String> missing =
                exchange("/api/v2/important-rules/" + id + "?version=2", HttpMethod.DELETE, issuer.admin(), null);
        assertProblem(missing, HttpStatus.NOT_FOUND, "IMPORTANT_RULE_NOT_FOUND");
    }

    @Test
    @DisplayName("reader и отсутствующий scope не разрешают mutation, anonymous получает 401")
    void given_nonAdminTokens_when_mutation_then_forbiddenOrUnauthorized() {
        String body = """
                {"name":"%s-security","metricType":"TRACES","definitionName":null,"groupByKey":null,
                 "position":0,"enabled":true,"criteria":[]}
                """.formatted(prefix);
        assertThat(exchange("/api/v2/analytics/widgets", HttpMethod.POST, issuer.reader(), body)
                        .getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(exchange(
                                "/api/v2/analytics/widgets",
                                HttpMethod.POST,
                                issuer.token("nobody").mint(),
                                body)
                        .getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(exchange("/api/v2/analytics/widgets", HttpMethod.POST, null, body)
                        .getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("невалидный UUID и доменная ошибка настройки возвращают ProblemDetail со стабильным кодом")
    void given_invalidSettingsRequest_when_called_then_problemDetails() {
        ResponseEntity<String> invalidId =
                exchange("/api/v2/analytics/widgets/not-a-uuid", HttpMethod.PUT, issuer.admin(), """
                {"name":"bad","metricType":"TRACES","definitionName":null,"groupByKey":null,
                 "position":0,"enabled":true,"version":1,"criteria":[]}
                """);
        assertProblem(invalidId, HttpStatus.BAD_REQUEST, "INVALID_SETTINGS_ID");

        ResponseEntity<String> emptyRule =
                exchange("/api/v2/important-rules", HttpMethod.POST, issuer.admin(), """
                {"name":"%s-invalid-rule","retention":"PT24H","enabled":true,"criteria":[]}
                """.formatted(prefix));
        assertProblem(emptyRule, HttpStatus.BAD_REQUEST, "INVALID_IMPORTANT_TRACE_RULE");
    }

    @Test
    @DisplayName("нечисловая DELETE version возвращает generic 400 без кода ошибки UUID настройки")
    void given_malformedDeleteVersion_when_called_then_genericBadRequest() {
        ResponseEntity<String> response = exchange(
                "/api/v2/analytics/widgets/20000000-0000-0000-0000-000000000001?version=abc",
                HttpMethod.DELETE,
                issuer.admin(),
                null);

        assertProblem(response, HttpStatus.BAD_REQUEST, "INVALID_REQUEST_PARAMETER");
        assertThat(response.getBody()).doesNotContain("INVALID_SETTINGS_ID");
    }

    private String ruleCreateBody(String name, int retentionHours, String first, String second) {
        return """
                {"name":"%s","retention":"PT%dH","enabled":true,"criteria":[
                  {"key":"%s","value":"%s"},{"key":"%s","value":"%s"}]}
                """.formatted(name, retentionHours, indexedKey, first, indexedKey, second);
    }

    private String ruleUpdateBody(String name, int retentionHours, int version, String first, String second) {
        return """
                {"name":"%s","retention":"PT%dH","enabled":true,"version":%d,"criteria":[
                  {"key":"%s","value":"%s"},{"key":"%s","value":"%s"}]}
                """.formatted(name, retentionHours, version, indexedKey, first, indexedKey, second);
    }

    /** Отсутствующий token означает anonymous, отсутствующий body — запрос без тела. */
    private ResponseEntity<String> exchange(
            String path, HttpMethod method, @Nullable String token, @Nullable String body) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
        if (body != null) {
            headers.setContentType(MediaType.APPLICATION_JSON);
        }
        return rest.exchange(path, method, new HttpEntity<>(body, headers), String.class);
    }

    private void assertProblem(ResponseEntity<String> response, HttpStatus status, String code) {
        assertThat(response.getStatusCode()).isEqualTo(status);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(mapper.readTree(response.getBody()).get("code").asString()).isEqualTo(code);
    }
}
