package ru.aasmc.tracing.collector.opensearch.operation;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch.generic.Requests;
import org.opensearch.client.opensearch.generic.Response;
import org.opensearch.client.transport.httpclient5.ResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.NullNode;

/** Общий transport operation-адаптеров: закрывает response, сохраняет HTTP status и не скрывает storage failures. */
final class OperationHttpClient {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final OpenSearchClient client;

    OperationHttpClient(OpenSearchClient client) {
        this.client = client;
    }

    /** Выполняет generic request и возвращает разобранное тело после закрытия transport resource. */
    HttpResult request(String method, String endpoint, Map<String, String> query, String body) {
        try {
            Requests.JsonBodyBuilder builder =
                    Requests.builder().method(method).endpoint(endpoint).query(query);
            if (body != null) {
                builder.json(body);
            }
            try (Response response = client.generic().execute(builder.build())) {
                JsonNode responseBody = response.getBody()
                        .map(content -> {
                            String text = content.bodyAsString();
                            return text.isBlank() ? NullNode.getInstance() : JSON.readTree(text);
                        })
                        .orElseGet(NullNode::getInstance);
                HttpResult result = new HttpResult(response.getStatus(), responseBody);
                rejectMissingIndex(result, method, endpoint);
                return result;
            }
        } catch (ResponseException exception) {
            if (exception.status() == 404 && exception.getMessage().contains("index_not_found_exception")) {
                throw new UncheckedIOException(
                        "Operation OpenSearch index is missing: " + method + " " + endpoint, exception);
            }
            return new HttpResult(exception.status(), NullNode.getInstance());
        } catch (IOException exception) {
            throw new UncheckedIOException(
                    "Operation OpenSearch request failed: " + method + " " + endpoint, exception);
        }
    }

    /** Отклоняет любой неожиданный HTTP status с именем логической операции, но без payload пользователя. */
    static void require(HttpResult response, String operation, int... allowed) {
        for (int status : allowed) {
            if (response.status() == status) {
                return;
            }
        }
        throw new IllegalStateException(
                "Operation OpenSearch request failed: " + operation + ", status=" + response.status());
    }

    /** Generic 404 документа допустим вызывающим, а 404 всего index всегда является storage failure. */
    private static void rejectMissingIndex(HttpResult response, String method, String endpoint) {
        JsonNode type = response.body().path("error").path("type");
        if (response.status() == 404 && type.isString() && "index_not_found_exception".equals(type.stringValue())) {
            throw new UncheckedIOException(
                    "Operation OpenSearch index is missing: " + method + " " + endpoint,
                    new IOException(response.body().path("error").toString()));
        }
    }

    /** Проверенный status и тело ответа без открытого HTTP resource. */
    record HttpResult(int status, JsonNode body) {}
}
