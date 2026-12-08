package ru.aasmc.tracing.collector.opensearch.important;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch.generic.Requests;
import org.opensearch.client.opensearch.generic.Response;
import org.opensearch.client.transport.httpclient5.ResponseException;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.NullNode;

/** Низкоуровневые realtime/CAS вызовы important documents с явной проверкой HTTP-результата. */
final class ImportantOpenSearchStore {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final OpenSearchClient client;
    private final String prefix;

    ImportantOpenSearchStore(OpenSearchClient client, String prefix) {
        this.client = client;
        this.prefix = prefix;
    }

    /** Читает registry realtime по deterministic ID и routing, не полагаясь на задержку search refresh. */
    Optional<RegistrySnapshot> registry(TraceId traceId) {
        HttpResult response = request(
                "GET",
                "/" + index("important-registry") + "/_doc/" + traceId.toHex(),
                Map.of("realtime", "true", "routing", traceId.toHex()),
                null);
        if (response.status() == 404) {
            return Optional.empty();
        }
        require(response, "read important registry", 200);
        return Optional.of(new RegistrySnapshot(
                ImportantRegistryDocument.fromJson(response.body().get("_source")),
                response.body().get("_seq_no").longValue(),
                response.body().get("_primary_term").longValue()));
    }

    /** Создаёт или CAS-обновляет registry; conflict возвращается вызывающему для повторного realtime чтения. */
    boolean putRegistry(RegistrySnapshot expected, ImportantRegistryDocument document, boolean create) {
        return putRegistry(expected, document, create, false);
    }

    /** Делает DELETING сразу видимым следующей cleanup-странице, не добавляя refresh на ingest hot path. */
    boolean putRegistryForCleanup(RegistrySnapshot expected, ImportantRegistryDocument document) {
        return putRegistry(expected, document, false, true);
    }

    private boolean putRegistry(
            RegistrySnapshot expected, ImportantRegistryDocument document, boolean create, boolean refresh) {
        Map<String, String> query = new HashMap<>();
        query.put("routing", document.traceId().toHex());
        query.put("wait_for_active_shards", "1");
        if (refresh) {
            query.put("refresh", "wait_for");
        }
        if (create) {
            query.put("op_type", "create");
        } else {
            query.put("if_seq_no", Long.toString(expected.seqNo()));
            query.put("if_primary_term", Long.toString(expected.primaryTerm()));
        }
        HttpResult response = request(
                "PUT",
                "/" + index("important-registry") + "/_doc/"
                        + document.traceId().toHex(),
                query,
                document.toJson().toString());
        if (response.status() == 409) {
            return false;
        }
        require(response, "write important registry", create ? 201 : 200);
        return true;
    }

    /** Читает любой important child realtime; используется для слияния last_seen_at ресурса перед повтором. */
    Optional<DocumentSnapshot> document(String family, String id, String routing) {
        HttpResult response = request(
                "GET", "/" + index(family) + "/_doc/" + id, Map.of("realtime", "true", "routing", routing), null);
        if (response.status() == 404) {
            return Optional.empty();
        }
        require(response, "read important document", 200);
        return Optional.of(new DocumentSnapshot(
                response.body().get("_source"),
                response.body().get("_seq_no").longValue(),
                response.body().get("_primary_term").longValue()));
    }

    /** Возвращает found IDs одной realtime multi-get страницы с общим per-trace routing. */
    Set<String> existingDocuments(String family, List<String> ids, String routing) {
        if (ids.isEmpty()) {
            return Set.of();
        }
        var body = JSON.createObjectNode();
        var idArray = body.putArray("ids");
        ids.forEach(idArray::add);
        HttpResult response = request(
                "GET", "/" + index(family) + "/_mget", Map.of("realtime", "true", "routing", routing), body.toString());
        require(response, "read important document IDs", 200);
        Set<String> found = new HashSet<>();
        response.body().get("docs").forEach(document -> {
            if (document.path("found").booleanValue()) {
                found.add(document.get("_id").stringValue());
            }
        });
        return found;
    }

    /** Обновляет resource только по прочитанным seq/term, чтобы concurrent late spans не потеряли last_seen_at. */
    boolean putDocument(String family, String id, String routing, DocumentSnapshot expected, JsonNode source) {
        HttpResult response = request(
                "PUT",
                "/" + index(family) + "/_doc/" + id,
                Map.of(
                        "routing",
                        routing,
                        "wait_for_active_shards",
                        "1",
                        "if_seq_no",
                        Long.toString(expected.seqNo()),
                        "if_primary_term",
                        Long.toString(expected.primaryTerm())),
                source.toString());
        if (response.status() == 409) {
            return false;
        }
        require(response, "update important document", 200);
        return true;
    }

    /** Удаляет registry последним, одним CAS с теми же seq/term, которые подтвердили deletion token. */
    boolean deleteRegistry(RegistrySnapshot snapshot) {
        ImportantRegistryDocument document = snapshot.document();
        HttpResult response = request(
                "DELETE",
                "/" + index("important-registry") + "/_doc/"
                        + document.traceId().toHex(),
                Map.of(
                        "routing", document.traceId().toHex(),
                        "if_seq_no", Long.toString(snapshot.seqNo()),
                        "if_primary_term", Long.toString(snapshot.primaryTerm()),
                        "refresh", "true"),
                null);
        if (response.status() == 404 || response.status() == 409) {
            return false;
        }
        require(response, "delete important registry", 200);
        return true;
    }

    /** Возвращает полное имя permanent important index; temporary buckets здесь не создаются. */
    String index(String family) {
        return prefix + "-" + family + "-v1";
    }

    /** Выполняет generic request и закрывает response до разбора результата вызывающим кодом. */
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
                return new HttpResult(response.getStatus(), responseBody);
            }
        } catch (ResponseException exception) {
            return new HttpResult(exception.status(), NullNode.getInstance());
        } catch (IOException exception) {
            throw new UncheckedIOException(
                    "Important OpenSearch request failed: " + method + " " + endpoint, exception);
        }
    }

    /** Отклоняет неожиданный HTTP status без вывода документов или пользовательских атрибутов в сообщение. */
    static void require(HttpResult response, String operation, int... allowed) {
        for (int status : allowed) {
            if (response.status() == status) {
                return;
            }
        }
        throw new IllegalStateException(
                "Important OpenSearch request failed: " + operation + ", status=" + response.status());
    }

    /** Проверенный HTTP status и разобранное тело ответа. */
    record HttpResult(int status, JsonNode body) {}

    /** Registry вместе с CAS-метаданными; технические поля не входят в content hash. */
    record RegistrySnapshot(ImportantRegistryDocument document, long seqNo, long primaryTerm) {}

    /** Realtime child и его CAS-метаданные. */
    record DocumentSnapshot(JsonNode source, long seqNo, long primaryTerm) {}
}
