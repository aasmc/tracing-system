package ru.aasmc.tracing.collector.opensearch.operation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.SortOrder;
import org.opensearch.client.opensearch._types.mapping.FieldType;
import org.opensearch.client.opensearch._types.query_dsl.Query;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.opensearch.client.opensearch.core.SearchResponse;
import org.opensearch.client.opensearch.core.search.Hit;
import ru.aasmc.tracing.collector.opensearch.operation.OperationHttpClient.HttpResult;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchReadSession;
import tools.jackson.databind.JsonNode;

/** Realtime CAS и bounded PIT/search_after чтение operation documents с разрешением tombstone chains. */
final class OperationDocumentStore {

    private static final int PAGE_SIZE = 1_000;

    private final OperationHttpClient http;
    private final OpenSearchQueryExecutor executor;
    private final String index;

    OperationDocumentStore(OpenSearchClient client, OpenSearchQueryExecutor executor, String prefix) {
        http = new OperationHttpClient(client);
        this.executor = executor;
        index = prefix + "-operation-v1";
    }

    /** Читает document realtime вместе с seq/term для последующего CAS. */
    Optional<Snapshot> get(UUID id) {
        HttpResult response = http.request("GET", "/" + index + "/_doc/" + id, Map.of("realtime", "true"), null);
        if (response.status() == 404) {
            return Optional.empty();
        }
        OperationHttpClient.require(response, "read operation", 200);
        return Optional.of(new Snapshot(
                OperationDocument.fromJson(response.body().get("_source")),
                response.body().get("_seq_no").longValue(),
                response.body().get("_primary_term").longValue()));
    }

    /** Создаёт новый deterministic ID или полностью заменяет document только по seq/term. */
    boolean put(@Nullable Snapshot expected, OperationDocument document) {
        Map<String, String> query = new HashMap<>();
        query.put("refresh", "wait_for");
        query.put("wait_for_active_shards", "1");
        if (expected == null) {
            query.put("op_type", "create");
        } else {
            query.put("if_seq_no", Long.toString(expected.seqNo()));
            query.put("if_primary_term", Long.toString(expected.primaryTerm()));
        }
        HttpResult response = http.request(
                "PUT",
                "/" + index + "/_doc/" + document.id(),
                query,
                document.toJson().toString());
        if (response.status() == 404 || response.status() == 409) {
            return false;
        }
        OperationHttpClient.require(response, "write operation", expected == null ? 201 : 200);
        return true;
    }

    /** Удаляет document тем же CAS; conflict означает, что cleanup повторит чтение на следующем цикле. */
    boolean delete(Snapshot expected) {
        Map<String, String> query = new HashMap<>();
        query.put("if_seq_no", Long.toString(expected.seqNo()));
        query.put("if_primary_term", Long.toString(expected.primaryTerm()));
        query.put("refresh", "wait_for");
        query.put("wait_for_active_shards", "1");
        HttpResult response = http.request(
                "DELETE", "/" + index + "/_doc/" + expected.document().id(), query, null);
        if (response.status() == 404 || response.status() == 409) {
            return false;
        }
        OperationHttpClient.require(response, "delete operation", 200);
        return true;
    }

    /** Открывает независимый PIT и возвращает полный набор definition страницами с уникальным id sort key. */
    List<Snapshot> scan(@Nullable String definitionName) {
        try (OpenSearchReadSession session = executor.open(index)) {
            return scan(session, definitionName);
        }
    }

    /** Читает только concrete operation index в service-owned PIT, даже при definitionName=null и mixed aliases. */
    List<Snapshot> scan(OpenSearchReadSession session, @Nullable String definitionName) {
        List<Snapshot> result = new ArrayList<>();
        List<FieldValue> after = null;
        while (true) {
            SearchRequest.Builder request = new SearchRequest.Builder()
                    .size(PAGE_SIZE)
                    .seqNoPrimaryTerm(true)
                    .sort(sort -> sort.field(
                            field -> field.field("id").order(SortOrder.Asc).unmappedType(FieldType.Keyword)));
            Query operationIndex =
                    Query.of(query -> query.term(term -> term.field("_index").value(FieldValue.of(index))));
            if (definitionName == null) {
                request.query(operationIndex);
            } else {
                request.query(Query.of(query -> query.bool(bool -> bool.filter(List.of(
                        operationIndex,
                        Query.of(definition -> definition.term(
                                term -> term.field("definition_name").value(FieldValue.of(definitionName)))))))));
            }
            if (after != null) {
                request.searchAfter(after);
            }
            SearchResponse<JsonNode> response = session.search(request, JsonNode.class);
            List<Hit<JsonNode>> hits = response.hits().hits();
            for (Hit<JsonNode> hit : hits) {
                result.add(new Snapshot(
                        OperationDocument.fromJson(hit.source()),
                        hit.seqNo() == null ? 0 : hit.seqNo(),
                        hit.primaryTerm() == null ? 0 : hit.primaryTerm()));
            }
            if (hits.size() < PAGE_SIZE) {
                return List.copyOf(result);
            }
            after = hits.getLast().sort();
        }
    }

    /**
     * Разрешает все tombstone chains до live winner и дедуплицирует по winner ID. Цикл или отсутствующий winner не
     * возвращается как частичная операция; читатель видит либо согласованный live document, либо его отсутствие.
     */
    List<Snapshot> resolve(List<Snapshot> documents) {
        Map<UUID, Snapshot> byId = new LinkedHashMap<>();
        documents.forEach(document -> byId.put(document.document().id(), document));
        Map<UUID, Snapshot> resolved = new LinkedHashMap<>();
        for (Snapshot document : documents) {
            Snapshot winner = resolveOne(document, byId);
            if (winner != null) {
                resolved.putIfAbsent(winner.document().id(), winner);
            }
        }
        return List.copyOf(resolved.values());
    }

    /** Возвращает live winner одного document по уже прочитанному набору; отсутствующая цель означает empty result. */
    @Nullable
    Snapshot resolveOne(Snapshot document, Map<UUID, Snapshot> byId) {
        Snapshot current = document;
        int remaining = byId.size() + 1;
        while (current.document().mergedInto() != null && remaining-- > 0) {
            current = byId.get(current.document().mergedInto());
            if (current == null) {
                return null;
            }
        }
        return current.document().mergedInto() == null ? current : null;
    }

    /** Operation source и CAS-метаданные из realtime GET или PIT hit с seq_no/primary_term. */
    record Snapshot(OperationDocument document, long seqNo, long primaryTerm) {}
}
