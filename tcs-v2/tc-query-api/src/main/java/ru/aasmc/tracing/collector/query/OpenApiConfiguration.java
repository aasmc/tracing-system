package ru.aasmc.tracing.collector.query;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Описание OpenAPI для генерируемого документа {@code /v3/api-docs}: springdoc строит пути и схемы из
 * контроллеров и записей представлений; здесь задаются заголовок, схема безопасности Bearer JWT и то, что из
 * кода не выводится, — динамические критерии поиска {@code attr.*}, общая схема ошибок RFC 9457 с кодами,
 * реальные ответы с ошибками и заголовок {@code Warning}. Порядок наполнения фиксирован, поэтому документ
 * детерминирован для одного кода; его каноническая копия лежит в ресурсах модуля
 * ({@code openapi/tc-query-api.openapi.yaml}) и сверяется с живым документом тестом.
 */
@Configuration(proxyBeanMethods = false)
class OpenApiConfiguration {

    private static final String BEARER_SCHEME = "bearer";
    private static final String PROBLEM_MEDIA_TYPE = "application/problem+json";
    private static final String PROBLEM_REF = "#/components/schemas/ProblemDetail";

    @Bean
    OpenAPI tcQueryApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("TCS Query API")
                        .description(
                                "Поиск и чтение трейсов, бизнес-операций и глобальных настроек Trace Collector System")
                        .version("v2"))
                // относительный адрес вместо сгенерированного с портом: документ должен быть детерминирован
                .servers(List.of(new Server().url("/")))
                .components(new Components()
                        .addSecuritySchemes(
                                BEARER_SCHEME,
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.HTTP)
                                        .scheme("bearer")
                                        .bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER_SCHEME));
    }

    /**
     * Дополняет сгенерированный документ тем, что springdoc не выводит из кода: расширение
     * {@code x-attr-criteria} описывает динамические критерии поиска (префикс параметров, строковые значения,
     * хотя бы один критерий, повтор параметра — отдельное «И»-условие), общая схема {@code ProblemDetail} и
     * ответы с ошибками привязаны к операциям, у поиска задокументирован заголовок {@code Warning}.
     */
    @Bean
    OpenApiCustomizer apiContractCustomizer() {
        return openApi -> {
            openApi.getComponents().addSchemas("ProblemDetail", problemDetailSchema());
            Paths paths = openApi.getPaths();

            Operation search = paths.get("/api/v2/traces").getGet();
            search.addExtension("x-attr-criteria", attrCriteria());
            search.getResponses().get("200").addHeaderObject("Warning", warningHeader());
            problem(search, "400");
            problem(search, "503");

            Operation traceById = paths.get("/api/v2/traces/{traceId}").getGet();
            problem(traceById, "400");
            problem(traceById, "404");
            problem(traceById, "503");

            Operation spanById = paths.get("/api/v2/spans/{spanId}").getGet();
            problem(spanById, "400");
            problem(spanById, "503");

            Operation traceOperations =
                    paths.get("/api/v2/traces/{traceId}/business-operations").getGet();
            problem(traceOperations, "400");
            problem(traceOperations, "503");

            problem(paths.get("/api/v2/attribute-keys").getGet(), "503");
            problem(paths.get("/api/v2/business-operation-definitions").getGet(), "503");

            Operation operationByValue =
                    paths.get("/api/v2/business-operations/{definition}").getGet();
            problem(operationByValue, "400");
            problem(operationByValue, "404");
            problem(operationByValue, "503");

            settingsMutation(paths.get("/api/v2/analytics/widgets").getPost(), false);
            settingsMutation(paths.get("/api/v2/analytics/widgets/{id}").getPut(), true);
            settingsMutation(paths.get("/api/v2/analytics/widgets/{id}").getDelete(), true);
            settingsMutation(paths.get("/api/v2/important-rules").getPost(), false);
            settingsMutation(paths.get("/api/v2/important-rules/{id}").getPut(), true);
            settingsMutation(paths.get("/api/v2/important-rules/{id}").getDelete(), true);

            Operation importantSearch = paths.get("/api/v2/important-traces").getGet();
            importantSearch.addExtension("x-attr-criteria", importantAttrCriteria());
            problem(importantSearch, "400");
            problem(importantSearch, "503");
            Operation importantStats =
                    paths.get("/api/v2/important-traces/stats").getGet();
            problem(importantStats, "400");
            problem(importantStats, "503");

            for (String path : List.of(
                    "/api/v2/analytics", "/api/v2/analytics/attribute-values", "/api/v2/important-operations")) {
                Operation operation = paths.get(path).getGet();
                problem(operation, "400");
                problem(operation, "503");
            }
        };
    }

    private static Map<String, Object> importantAttrCriteria() {
        Map<String, Object> criteria = attrCriteria();
        criteria.put("minItems", 0);
        criteria.put("description", """
                Optional repeated attr.<key>=<value> filters; all distinct pairs must match across important \
                trace spans, without the ordinary retention clamp""");
        return criteria;
    }

    private static void settingsMutation(Operation operation, boolean includesResource) {
        operation.setSecurity(List.of(new SecurityRequirement().addList(BEARER_SCHEME, List.of("tcs.admin"))));
        problem(operation, "400");
        if (includesResource) {
            problem(operation, "404");
            problem(operation, "409");
        }
        operation
                .getResponses()
                .addApiResponse("401", new ApiResponse().description("Bearer JWT is missing or invalid"));
        operation
                .getResponses()
                .addApiResponse("403", new ApiResponse().description("The tcs.admin scope is required"));
    }

    private static Map<String, Object> attrCriteria() {
        Map<String, Object> criteria = new LinkedHashMap<>();
        criteria.put("prefix", "attr.");
        criteria.put("valueSchema", Map.of("type", "string"));
        criteria.put("minItems", 1);
        criteria.put("repeatable", true);
        criteria.put("description", """
                Search criteria are repeated attr.<key>=<value> query parameters: at least one is required, \
                every value of a repeated key is a separate criterion AND-ed across the trace's spans, \
                exact duplicates count once""");
        return criteria;
    }

    private static Header warningHeader() {
        return new Header().schema(new StringSchema()).description("""
                RFC 7234 warning 299 emitted when a search parameter was relaxed \
                (clamped from or limit); one header per warning, exposed to CORS clients""");
    }

    private static void problem(Operation operation, String status) {
        String description = switch (status) {
            case "400" -> "Invalid parameters; the code property names the violation";
            case "404" -> "The requested resource was not found";
            case "409" -> "The supplied settings version is stale";
            default -> "The query exceeded the statement timeout; add a criterion or narrow the time range";
        };
        ApiResponse response = new ApiResponse()
                .description(description)
                .content(new Content()
                        .addMediaType(PROBLEM_MEDIA_TYPE, new MediaType().schema(new Schema<>().$ref(PROBLEM_REF))));
        operation.getResponses().addApiResponse(status, response);
    }

    private static Schema<?> problemDetailSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.setDescription("RFC 9457 problem detail with the stable machine-readable code property");
        schema.addProperty("type", new StringSchema().format("uri"));
        schema.addProperty("title", new StringSchema());
        schema.addProperty("status", new IntegerSchema());
        schema.addProperty("detail", new StringSchema());
        schema.addProperty("instance", new StringSchema().format("uri"));
        schema.addProperty("code", new StringSchema().description("Stable error code, e.g. TRACE_NOT_FOUND"));
        return schema;
    }
}
