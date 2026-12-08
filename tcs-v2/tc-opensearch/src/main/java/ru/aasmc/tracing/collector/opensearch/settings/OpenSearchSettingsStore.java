package ru.aasmc.tracing.collector.opensearch.settings;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.SortOrder;
import org.opensearch.client.opensearch._types.query_dsl.Query;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.opensearch.client.opensearch.core.SearchResponse;
import org.opensearch.client.opensearch.core.search.Hit;
import org.opensearch.client.opensearch.generic.Requests;
import org.opensearch.client.opensearch.generic.Response;
import org.opensearch.client.transport.httpclient5.ResponseException;
import org.springframework.dao.DuplicateKeyException;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchReadSession;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.NullNode;
import tools.jackson.databind.node.ObjectNode;

/** Низкоуровневые realtime/CAS операции и bounded PIT-чтение versioned settings index. */
final class OpenSearchSettingsStore {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final OpenSearchClient client;
    private final OpenSearchQueryExecutor executor;
    private final String index;
    private final int pageSize;

    OpenSearchSettingsStore(OpenSearchClient client, OpenSearchQueryExecutor executor, String prefix, int pageSize) {
        if (pageSize < 1 || pageSize > 1_000) {
            throw new IllegalArgumentException("Settings page size must be between 1 and 1000");
        }
        this.client = client;
        this.executor = executor;
        index = prefix + "-settings-v1";
        this.pageSize = pageSize;
    }

    /** Realtime GET возвращает документ вместе с seq/term, необходимыми для последующего CAS. */
    Optional<SettingsSnapshot> get(String kind, UUID id) {
        HttpResult response =
                request("GET", "/" + index + "/_doc/" + documentId(kind, id), Map.of("realtime", "true"), null);
        if (response.status() == 404
                || response.status() == 200 && !response.body().path("found").booleanValue()) {
            return Optional.empty();
        }
        require(response, "read settings document", 200);
        return Optional.of(new SettingsSnapshot(
                (ObjectNode) response.body().get("_source"),
                response.body().get("_seq_no").longValue(),
                response.body().get("_primary_term").longValue()));
    }

    /** Создаёт только новый deterministic ID; HTTP 409 становится duplicate key, а не молчаливой перезаписью. */
    void create(String kind, UUID id, ObjectNode source) {
        Map<String, String> query = new HashMap<>();
        query.put("refresh", "wait_for");
        query.put("wait_for_active_shards", "1");
        HttpResult response =
                request("PUT", "/" + index + "/_create/" + documentId(kind, id), query, source.toString());
        if (response.status() == 409) {
            throw new DuplicateKeyException("Settings document already exists: " + kind + ":" + id);
        }
        require(response, "create settings document", 201);
    }

    /** Проверяет доменную версию по realtime GET и атомарно сверяет seq/term при полной замене документа. */
    boolean update(String kind, UUID id, long expectedVersion, ObjectNode source) {
        Optional<SettingsSnapshot> current = get(kind, id);
        if (current.isEmpty() || current.orElseThrow().version() != expectedVersion) {
            return false;
        }
        SettingsSnapshot expected = current.orElseThrow();
        Map<String, String> query = mutationQuery(expected);
        HttpResult response = request("PUT", "/" + index + "/_doc/" + documentId(kind, id), query, source.toString());
        if (response.status() == 404 || response.status() == 409) {
            return false;
        }
        require(response, "update settings document", 200);
        return true;
    }

    /** Удаляет только realtime-версию с ожидаемыми domain version, seq_no и primary_term. */
    boolean delete(String kind, UUID id, long expectedVersion) {
        Optional<SettingsSnapshot> current = get(kind, id);
        if (current.isEmpty() || current.orElseThrow().version() != expectedVersion) {
            return false;
        }
        SettingsSnapshot expected = current.orElseThrow();
        HttpResult response =
                request("DELETE", "/" + index + "/_doc/" + documentId(kind, id), mutationQuery(expected), null);
        if (response.status() == 404 || response.status() == 409) {
            return false;
        }
        require(response, "delete settings document", 200);
        return true;
    }

    /**
     * Читает полный список страницами не больше pageSize в одном PIT. Уникальный id — последний sort key, поэтому
     * search_after не пропускает и не повторяет документы; mutations после создания PIT видны только следующему снимку.
     */
    <T> List<T> list(String kind, List<String> sortFields, Function<JsonNode, T> converter) {
        try (OpenSearchReadSession session = executor.open(index)) {
            List<T> result = new ArrayList<>();
            List<FieldValue> after = null;
            while (true) {
                SearchRequest.Builder request = new SearchRequest.Builder()
                        .size(pageSize)
                        .query(Query.of(
                                query -> query.term(term -> term.field("kind").value(FieldValue.of(kind)))));
                sortFields.forEach(field -> request.sort(
                        sort -> sort.field(options -> options.field(field).order(SortOrder.Asc))));
                if (after != null) {
                    request.searchAfter(after);
                }
                SearchResponse<JsonNode> response = session.search(request, JsonNode.class);
                List<Hit<JsonNode>> hits = response.hits().hits();
                hits.forEach(hit -> result.add(converter.apply(hit.source())));
                if (hits.size() < pageSize) {
                    return List.copyOf(result);
                }
                after = hits.getLast().sort();
            }
        }
    }

    private static Map<String, String> mutationQuery(SettingsSnapshot expected) {
        Map<String, String> query = new HashMap<>();
        query.put("if_seq_no", Long.toString(expected.seqNo()));
        query.put("if_primary_term", Long.toString(expected.primaryTerm()));
        query.put("refresh", "wait_for");
        query.put("wait_for_active_shards", "1");
        return query;
    }

    private static String documentId(String kind, UUID id) {
        return kind + ":" + id;
    }

    /** Выполняет generic request и закрывает HTTP response до возврата разобранного тела. */
    private HttpResult request(String method, String endpoint, Map<String, String> query, String body) {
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
                // Отсутствие всего index — storage failure, а не отсутствие настройки или stale CAS.
                throw new UncheckedIOException(
                        "Settings OpenSearch index is missing: " + method + " " + endpoint, exception);
            }
            return new HttpResult(exception.status(), NullNode.getInstance());
        } catch (IOException exception) {
            throw new UncheckedIOException("Settings OpenSearch request failed: " + method + " " + endpoint, exception);
        }
    }

    /** Generic client может вернуть 404 обычным response; тип ошибки отличает missing index от missing document. */
    private static void rejectMissingIndex(HttpResult response, String method, String endpoint) {
        JsonNode errorType = response.body().path("error").path("type");
        if (response.status() == 404
                && errorType.isString()
                && "index_not_found_exception".equals(errorType.stringValue())) {
            throw new UncheckedIOException(
                    "Settings OpenSearch index is missing: " + method + " " + endpoint,
                    new IOException(response.body().path("error").toString()));
        }
    }

    /** Оставляет transport/storage failures видимыми: только ожидаемые 404/409 обрабатываются вызывающим кодом. */
    private static void require(HttpResult response, String operation, int expected) {
        if (response.status() != expected) {
            throw new IllegalStateException(
                    "Settings OpenSearch request failed: " + operation + ", status=" + response.status());
        }
    }

    /** Проверенный HTTP status и тело ответа без открытого transport resource. */
    private record HttpResult(int status, JsonNode body) {}

    /** Realtime document и CAS-метаданные; domain version читается независимо от технического version OpenSearch. */
    record SettingsSnapshot(ObjectNode source, long seqNo, long primaryTerm) {
        private long version() {
            return source.get("version").longValue();
        }
    }
}
