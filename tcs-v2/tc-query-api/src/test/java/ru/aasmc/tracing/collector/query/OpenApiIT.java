package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Живой документ OpenAPI совпадает с канонической копией в ресурсах байт в байт: обе стороны — вывод
 * одного генератора springdoc для одного кода, нормализация не нужна; адрес сервера в конфигурации
 * относительный, поэтому порт в документ не попадает. Любое случайное изменение путей или схем роняет тест.
 */
@QueryApiIT(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
class OpenApiIT {

    private static final String CANONICAL_RESOURCE = "openapi/tc-query-api.openapi.yaml";

    private final TestRestTemplate rest;
    private final ObjectMapper mapper;

    OpenApiIT(TestRestTemplate rest, ObjectMapper mapper) {
        this.rest = rest;
        this.mapper = mapper;
    }

    @Test
    @DisplayName("живой YAML-документ совпадает с канонической копией байт в байт")
    void given_runningApi_when_apiDocsFetched_then_matchesCommittedDocument() throws IOException {
        ResponseEntity<String> response = rest.getForEntity("/v3/api-docs.yaml", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        String canonical = new ClassPathResource(CANONICAL_RESOURCE).getContentAsString(StandardCharsets.UTF_8);
        assertThat(response.getBody()).isEqualTo(canonical);
    }

    @Test
    @DisplayName("JSON-вариант документа доступен и содержит все семнадцать путей и схему bearer")
    void given_runningApi_when_jsonApiDocsFetched_then_allPathsAndSecurity() {
        ResponseEntity<String> response = rest.getForEntity("/v3/api-docs", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode document = mapper.readTree(response.getBody());
        JsonNode paths = document.get("paths");
        assertThat(paths.size()).isEqualTo(17);
        assertThat(paths.has("/api/v2/traces")).isTrue();
        assertThat(paths.has("/api/v2/traces/{traceId}")).isTrue();
        assertThat(paths.has("/api/v2/traces/{traceId}/business-operations")).isTrue();
        assertThat(paths.has("/api/v2/spans/{spanId}")).isTrue();
        assertThat(paths.has("/api/v2/attribute-keys")).isTrue();
        assertThat(paths.has("/api/v2/business-operation-definitions")).isTrue();
        assertThat(paths.has("/api/v2/business-operations/{definition}")).isTrue();
        assertThat(paths.has("/api/v2/analytics")).isTrue();
        assertThat(paths.has("/api/v2/analytics/attribute-values")).isTrue();
        assertThat(paths.has("/api/v2/analytics/options")).isTrue();
        assertThat(paths.has("/api/v2/analytics/widgets")).isTrue();
        assertThat(paths.has("/api/v2/analytics/widgets/{id}")).isTrue();
        assertThat(paths.has("/api/v2/important-rules")).isTrue();
        assertThat(paths.has("/api/v2/important-rules/{id}")).isTrue();
        assertThat(paths.has("/api/v2/important-traces")).isTrue();
        assertThat(paths.has("/api/v2/important-traces/stats")).isTrue();
        assertThat(paths.has("/api/v2/important-operations")).isTrue();
        assertThat(document.get("components")
                        .get("securitySchemes")
                        .get("bearer")
                        .get("scheme")
                        .asString())
                .isEqualTo("bearer");
    }

    @Test
    @DisplayName("поиск документирует динамические критерии, заголовок Warning и общую схему ошибок")
    void given_apiDocs_when_inspected_then_dynamicCriteriaErrorsAndWarningDocumented() {
        JsonNode document =
                mapper.readTree(rest.getForEntity("/v3/api-docs", String.class).getBody());

        JsonNode search = document.get("paths").get("/api/v2/traces").get("get");
        JsonNode criteria = search.get("x-attr-criteria");
        assertThat(criteria).isNotNull();
        assertThat(criteria.get("prefix").asString()).isEqualTo("attr.");
        assertThat(criteria.get("valueSchema").get("type").asString()).isEqualTo("string");
        assertThat(criteria.get("minItems").asInt()).isEqualTo(1);
        assertThat(criteria.get("repeatable").asBoolean()).isTrue();

        JsonNode searchResponses = search.get("responses");
        assertThat(searchResponses.has("400")).isTrue();
        assertThat(searchResponses.has("503")).isTrue();
        assertThat(searchResponses.get("200").get("headers").has("Warning")).isTrue();
        assertThat(searchResponses
                        .get("400")
                        .get("content")
                        .get("application/problem+json")
                        .get("schema")
                        .get("$ref")
                        .asString())
                .endsWith("/ProblemDetail");

        JsonNode traceById =
                document.get("paths").get("/api/v2/traces/{traceId}").get("get");
        assertThat(traceById.get("responses").has("404")).isTrue();
        JsonNode operationByValue = document.get("paths")
                .get("/api/v2/business-operations/{definition}")
                .get("get");
        assertThat(operationByValue.get("responses").has("400")).isTrue();
        assertThat(operationByValue.get("responses").has("404")).isTrue();

        JsonNode problem = document.get("components").get("schemas").get("ProblemDetail");
        assertThat(problem).isNotNull();
        assertThat(problem.get("properties").has("code")).isTrue();
        assertThat(problem.get("properties").has("detail")).isTrue();

        JsonNode importantSearch =
                document.get("paths").get("/api/v2/important-traces").get("get");
        assertThat(importantSearch.get("x-attr-criteria").get("minItems").asInt())
                .isZero();
        assertThat(importantSearch.get("responses").has("400")).isTrue();
        assertThat(importantSearch.get("responses").has("503")).isTrue();
        JsonNode importantStats =
                document.get("paths").get("/api/v2/important-traces/stats").get("get");
        assertThat(importantStats.get("responses").has("400")).isTrue();
        assertThat(importantStats.get("responses").has("503")).isTrue();
        for (String path :
                List.of("/api/v2/analytics", "/api/v2/analytics/attribute-values", "/api/v2/important-operations")) {
            JsonNode responses = document.get("paths").get(path).get("get").get("responses");
            assertThat(responses.has("400")).isTrue();
            assertThat(responses.has("503")).isTrue();
        }
    }

    @Test
    @DisplayName("mutation настроек документируют успех, admin scope и ошибки 400, 404 и 409")
    void given_apiDocs_when_settingsMutationsInspected_then_securityAndProblemResponses() {
        JsonNode paths = mapper.readTree(
                        rest.getForEntity("/v3/api-docs", String.class).getBody())
                .get("paths");

        JsonNode createWidget = paths.get("/api/v2/analytics/widgets").get("post");
        assertThat(createWidget.get("security").get(0).get("bearer").get(0).asString())
                .isEqualTo("tcs.admin");
        assertThat(createWidget.get("responses").has("201")).isTrue();
        assertThat(createWidget.get("responses").has("200")).isFalse();
        assertThat(createWidget.get("responses").has("400")).isTrue();
        assertThat(createWidget.get("responses").has("401")).isTrue();
        assertThat(createWidget.get("responses").has("403")).isTrue();

        JsonNode createRule = paths.get("/api/v2/important-rules").get("post");
        assertThat(createRule.get("responses").has("201")).isTrue();
        assertThat(createRule.get("responses").has("200")).isFalse();
        assertThat(paths.get("/api/v2/analytics/widgets/{id}")
                        .get("delete")
                        .get("responses")
                        .has("204"))
                .isTrue();
        assertThat(paths.get("/api/v2/important-rules/{id}")
                        .get("delete")
                        .get("responses")
                        .has("204"))
                .isTrue();
        for (String path : List.of("/api/v2/analytics/widgets/{id}", "/api/v2/important-rules/{id}")) {
            JsonNode deleteResponses = paths.get(path).get("delete").get("responses");
            assertThat(deleteResponses.has("200")).isFalse();
            assertThat(deleteResponses.get("204").has("content")).isFalse();
            for (String method : List.of("put", "delete")) {
                JsonNode operation = paths.get(path).get(method);
                assertThat(operation.get("security").get(0).get("bearer").get(0).asString())
                        .isEqualTo("tcs.admin");
                assertThat(operation.get("responses").has("400")).isTrue();
                assertThat(operation.get("responses").has("404")).isTrue();
                assertThat(operation.get("responses").has("409")).isTrue();
                assertThat(operation
                                .get("responses")
                                .get("409")
                                .get("content")
                                .get("application/problem+json")
                                .get("schema")
                                .get("$ref")
                                .asString())
                        .endsWith("/ProblemDetail");
            }
        }
    }

    @Test
    @DisplayName("схемы выражают nullability полей представлений идиомой 3.1")
    void given_apiDocs_when_inspected_then_nullabilityMatchesViewRecords() {
        JsonNode schemas = mapper.readTree(
                        rest.getForEntity("/v3/api-docs", String.class).getBody())
                .get("components")
                .get("schemas");

        // nullable-компоненты записей представлений
        assertNullable(schemas, "TraceSearchPage", "nextCursor");
        assertNullable(schemas, "BusinessOperationView", "start");
        assertNullable(schemas, "BusinessOperationView", "end");
        assertNullable(schemas, "BusinessOperationView", "dataAsOf");
        assertNullable(schemas, "SpanView", "parentSpanId");
        assertNullable(schemas, "SpanView", "statusMessage");
        assertNullable(schemas, "LinkView", "traceState");
        assertNullable(schemas, "ScopeView", "version");
        assertNullable(schemas, "ResourceView", "schemaUrl");
        assertNullable(schemas, "TraceSummaryView", "expiresAt");
        assertNullable(schemas, "SpanMatch", "expiresAt");
        assertNullable(schemas, "AnalyticsWidgetResult", "definitionName");
        assertNullable(schemas, "AnalyticsWidgetResult", "groupByKey");
        assertNullable(schemas, "AnalyticsWidgetResult", "traceCount");
        assertNullable(schemas, "AnalyticsWidgetResult", "operationCount");
        assertNullable(schemas, "AnalyticsWidgetResult", "errorCount");
        assertNullable(schemas, "ImportantOperationPage", "nextCursor");

        // обязательные поля не расширены: у частичного трейса корень подставной, но не null
        assertNotNullable(schemas, "TraceView", "traceId");
        assertNotNullable(schemas, "TraceSummaryView", "rootSpanName");
        assertNotNullable(schemas, "TraceSummaryView", "rootServiceName");
        assertNotNullable(schemas, "SpanView", "spanId");
        assertNotNullable(schemas, "SpanView", "resource");
        assertNotNullable(schemas, "BusinessOperationView", "definition");
        assertNotNullable(schemas, "BusinessOperationView", "partial");
        assertNotNullable(schemas, "BusinessOperationView", "important");
        assertNotNullable(schemas, "BusinessOperationDefinitionView", "description");
        assertNotNullable(schemas, "AnalyticsResponse", "dataAsOf");
        assertNotNullable(schemas, "ImportantOperationView", "partial");
        assertNotNullable(schemas, "LinkView", "traceId");

        // свободная схема значения атрибута уже допускает null и не должна сужаться типом
        JsonNode value = schemas.get("AttributeView").get("properties").get("value");
        assertThat(value.has("type"))
                .as("AttributeView.value должна оставаться свободной схемой")
                .isFalse();
    }

    private static void assertNullable(JsonNode schemas, String schemaName, String field) {
        JsonNode type = schemas.get(schemaName).get("properties").get(field).get("type");
        String path = schemaName + "." + field;
        assertThat(type).as("%s: тип объявлен", path).isNotNull();
        assertThat(type.isArray()).as("%s: набор типов", path).isTrue();
        List<String> types = new ArrayList<>();
        type.forEach(entry -> types.add(entry.asString()));
        assertThat(types).as("%s: nullable", path).contains("null");
        assertThat(types).as("%s: исходный тип сохранён", path).hasSize(2);
    }

    private static void assertNotNullable(JsonNode schemas, String schemaName, String field) {
        JsonNode type = schemas.get(schemaName).get("properties").get(field).get("type");
        String path = schemaName + "." + field;
        assertThat(type).as("%s: тип объявлен", path).isNotNull();
        if (type.isArray()) {
            List<String> types = new ArrayList<>();
            type.forEach(entry -> types.add(entry.asString()));
            assertThat(types).as("%s: не nullable", path).doesNotContain("null");
        } else {
            assertThat(type.asString()).as("%s: не nullable", path).isNotEqualTo("null");
        }
    }
}
