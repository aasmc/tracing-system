package ru.aasmc.tracing.collector.opensearch.important;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.opensearch.client.opensearch.OpenSearchClient;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Удаляет expired important traces под per-trace DELETING состоянием и уникальным fencing token.
 * Children удаляются синхронными bounded delete_by_query с conflicts=abort в порядке attributes, spans, resources;
 * registry удаляется последним тем же token/CAS. Любой сбой оставляет невидимый DELETING для повторного запуска.
 */
public final class OpenSearchImportantTraceMaintenanceRepository {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<String> CHILDREN = List.of("important-attribute", "important-span", "important-resource");

    private final ImportantOpenSearchStore store;

    /** Создаёт cleanup repository для permanent important indices одного namespace. */
    public OpenSearchImportantTraceMaintenanceRepository(OpenSearchClient client, String prefix) {
        this.store = new ImportantOpenSearchStore(client, prefix);
    }

    /**
     * Обрабатывает не более limit expired/DELETING registry в порядке expiresAt/traceId. Повтор продолжает прежний
     * token; LIVE с новым неистёкшим expiresAt пропускается. Возвращаются только полностью удалённые registry.
     */
    public int deleteExpired(Instant now, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("Important cleanup page size must be positive");
        }
        ObjectNode request = JSON.createObjectNode();
        request.put("size", Math.min(limit, 1_000));
        request.put("track_total_hits", true);
        request.put("seq_no_primary_term", true);
        ObjectNode query = request.putObject("query").putObject("bool");
        query.put("minimum_should_match", 1);
        var should = query.putArray("should");
        should.addObject().putObject("range").putObject("expires_at").put("lte", now.toString());
        should.addObject().putObject("term").put("state", ImportantRegistryDocument.DELETING);
        request.putArray("sort").add("expires_at").add("trace_id");
        ImportantOpenSearchStore.HttpResult response = store.request(
                "POST", "/" + store.index("important-registry") + "/_search", Map.of(), request.toString());
        ImportantOpenSearchStore.require(response, "select expired important registry", 200);
        requireComplete(response.body());
        int deleted = 0;
        for (JsonNode hit : response.body().get("hits").get("hits")) {
            ImportantRegistryDocument selected = ImportantRegistryDocument.fromJson(hit.get("_source"));
            ImportantOpenSearchStore.RegistrySnapshot snapshot = new ImportantOpenSearchStore.RegistrySnapshot(
                    selected,
                    hit.get("_seq_no").longValue(),
                    hit.get("_primary_term").longValue());
            if (ImportantRegistryDocument.LIVE.equals(selected.state())
                    && selected.expiresAt().isAfter(now)) {
                continue;
            }
            if (ImportantRegistryDocument.LIVE.equals(selected.state())) {
                long token = newToken();
                ImportantRegistryDocument deleting = selected.deleting(now, token);
                if (!store.putRegistryForCleanup(snapshot, deleting)) {
                    continue;
                }
                selected = deleting;
            }
            deleteChildren(selected.traceId(), selected.deletionFencingToken());
            var current = store.registry(selected.traceId()).orElseThrow();
            if (!ImportantRegistryDocument.DELETING.equals(current.document().state())
                    || current.document().deletionFencingToken() != selected.deletionFencingToken()) {
                throw new IllegalStateException("Important registry changed before final deletion");
            }
            if (!store.deleteRegistry(current)) {
                throw new IllegalStateException("Important registry deletion lost CAS fencing");
            }
            deleted++;
        }
        return deleted;
    }

    /** Удаляет не более limit resources, для которых точный search не находит ни одного important span. */
    public int deleteOrphanedResources(int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("Important resource cleanup page size must be positive");
        }
        ObjectNode request = JSON.createObjectNode();
        request.put("size", Math.min(limit, 1_000));
        request.put("track_total_hits", true);
        request.putObject("query").putObject("match_all");
        request.putArray("sort").add("trace_id").add("resource_hash");
        ImportantOpenSearchStore.HttpResult resources = store.request(
                "POST", "/" + store.index("important-resource") + "/_search", Map.of(), request.toString());
        ImportantOpenSearchStore.require(resources, "select important resources", 200);
        requireComplete(resources.body());
        int deleted = 0;
        for (JsonNode hit : resources.body().get("hits").get("hits")) {
            String traceId = hit.get("_source").get("trace_id").stringValue();
            String resourceHash = hit.get("_source").get("resource_hash").stringValue();
            ObjectNode spanQuery = exactPair("trace_id", traceId, "resource_hash", resourceHash);
            spanQuery.put("size", 0);
            spanQuery.put("track_total_hits", true);
            ImportantOpenSearchStore.HttpResult spans = store.request(
                    "POST", "/" + store.index("important-span") + "/_search", Map.of(), spanQuery.toString());
            ImportantOpenSearchStore.require(spans, "check important resource references", 200);
            requireComplete(spans.body());
            if (spans.body().get("hits").get("total").get("value").longValue() == 0) {
                deleteByQuery(
                        "important-resource", traceId, exactPair("trace_id", traceId, "resource_hash", resourceHash));
                deleted++;
            }
        }
        return deleted;
    }

    /** Проверяет token перед каждым family и удаляет registry только после полного успеха всех children. */
    private void deleteChildren(TraceId traceId, long token) {
        if (token == 0) {
            throw new IllegalStateException("DELETING important registry has no fencing token");
        }
        for (String family : CHILDREN) {
            requireToken(traceId, token);
            ObjectNode query = JSON.createObjectNode();
            query.putObject("query").putObject("term").put("trace_id", traceId.toHex());
            deleteByQuery(family, traceId.toHex(), query);
        }
        requireToken(traceId, token);
    }

    /** Синхронный delete не создаёт неограниченные tasks и не скрывает version conflicts/failures. */
    private void deleteByQuery(String family, String routing, ObjectNode body) {
        ImportantOpenSearchStore.HttpResult response = store.request(
                "POST",
                "/" + store.index(family) + "/_delete_by_query",
                Map.of(
                        "routing", routing,
                        "conflicts", "abort",
                        "refresh", "true",
                        "wait_for_completion", "true"),
                body.toString());
        ImportantOpenSearchStore.require(response, "delete important children", 200);
        JsonNode result = response.body();
        if (result.path("timed_out").booleanValue()
                || result.path("version_conflicts").longValue() != 0
                || !result.path("failures").isEmpty()) {
            throw new IllegalStateException("Important child deletion was incomplete; retry with the same token");
        }
    }

    /** Realtime GET доказывает, что cleanup всё ещё владелец DELETING, а writer не изменил состояние. */
    private void requireToken(TraceId traceId, long token) {
        var current = store.registry(traceId).orElseThrow();
        ImportantRegistryDocument document = current.document();
        if (!ImportantRegistryDocument.DELETING.equals(document.state()) || document.deletionFencingToken() != token) {
            throw new IllegalStateException("Important deletion fencing token changed; destructive step rejected");
        }
    }

    /** Отклоняет timeout, shard failures и неточный total вместо возврата частичной cleanup-страницы. */
    private static void requireComplete(JsonNode response) {
        JsonNode shards = response.get("_shards");
        if (booleanField(response, "timed_out")
                || booleanField(response, "terminated_early")
                || shards == null
                || shards.path("failed").intValue() != 0
                || shards.path("successful").intValue() != shards.path("total").intValue()
                || response.get("hits").get("total") == null
                || !"eq"
                        .equals(response.get("hits")
                                .get("total")
                                .get("relation")
                                .stringValue())) {
            throw new IllegalStateException("Important maintenance search was incomplete");
        }
    }

    private static boolean booleanField(JsonNode source, String field) {
        JsonNode value = source.get(field);
        return value != null && value.booleanValue();
    }

    private static ObjectNode exactPair(String firstField, String firstValue, String secondField, String secondValue) {
        ObjectNode request = JSON.createObjectNode();
        var filters = request.putObject("query").putObject("bool").putArray("filter");
        filters.addObject().putObject("term").put(firstField, firstValue);
        filters.addObject().putObject("term").put(secondField, secondValue);
        return request;
    }

    private static long newToken() {
        long token = 0;
        while (token == 0) {
            token = ThreadLocalRandom.current().nextLong();
        }
        return token;
    }
}
