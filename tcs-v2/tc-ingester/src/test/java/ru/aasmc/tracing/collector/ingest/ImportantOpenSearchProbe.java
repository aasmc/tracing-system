package ru.aasmc.tracing.collector.ingest;

import java.io.IOException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.query_dsl.Query;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import tools.jackson.databind.JsonNode;

/** Читает production important registry/children вместо удалённых JDBC assertions, с refresh только в тесте. */
final class ImportantOpenSearchProbe {

    private final OpenSearchClient client;

    ImportantOpenSearchProbe(OpenSearchClient client) {
        this.client = client;
    }

    long registryCount(UUID traceId) {
        try {
            return client.get(
                                    get -> get.index("tc-important-registry-v1")
                                            .id(TraceId.fromUuid(traceId).toHex())
                                            .routing(TraceId.fromUuid(traceId).toHex())
                                            .realtime(true),
                                    JsonNode.class)
                            .found()
                    ? 1
                    : 0;
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot read important registry", exception);
        }
    }

    long count(String family, UUID traceId) {
        try {
            refresh(family);
            var response = client.search(
                    search -> search.index(index(family))
                            .size(0)
                            .trackTotalHits(total -> total.enabled(true))
                            .query(query -> query.term(term -> term.field("trace_id")
                                    .value(FieldValue.of(
                                            TraceId.fromUuid(traceId).toHex())))),
                    JsonNode.class);
            return response.hits().total().value();
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot count important documents", exception);
        }
    }

    long concreteSpanCount(UUID traceId) {
        try {
            client.indices().refresh(refresh -> refresh.index("tc-span-v1-*"));
            var response = client.search(
                    search -> search.index("tc-span-v1-*")
                            .size(0)
                            .trackTotalHits(total -> total.enabled(true))
                            .query(query -> query.term(term -> term.field("trace_id")
                                    .value(FieldValue.of(
                                            TraceId.fromUuid(traceId).toHex())))),
                    JsonNode.class);
            return response.hits().total().value();
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot count concrete ordinary spans", exception);
        }
    }

    long matchCount(UUID traceId) {
        return registryCount(traceId) == 0
                ? 0
                : registry(traceId).get("rule_matches").size();
    }

    long matchCount(UUID traceId, UUID ruleId) {
        if (registryCount(traceId) == 0) {
            return 0;
        }
        int count = 0;
        for (JsonNode match : registry(traceId).get("rule_matches")) {
            if (match.get("rule_id").stringValue().equals(ruleId.toString())) {
                count++;
            }
        }
        return count;
    }

    long attributeCount(UUID traceId, String key, String value) {
        try {
            refresh("important-attribute");
            var response = client.search(
                    search -> search.index("tc-important-attribute-v1")
                            .size(0)
                            .trackTotalHits(total -> total.enabled(true))
                            .query(Query.of(query -> query.bool(bool -> bool.filter(List.of(
                                    Query.of(q -> q.term(term -> term.field("trace_id")
                                            .value(FieldValue.of(
                                                    TraceId.fromUuid(traceId).toHex())))),
                                    Query.of(q ->
                                            q.term(term -> term.field("key").value(FieldValue.of(key)))),
                                    Query.of(q ->
                                            q.term(term -> term.field("value").value(FieldValue.of(value))))))))),
                    JsonNode.class);
            return response.hits().total().value();
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot count important attributes", exception);
        }
    }

    Set<String> attributeKeys(UUID traceId) {
        try {
            refresh("attribute");
            Set<String> result = new LinkedHashSet<>();
            var response = client.search(
                    search -> search.index("tc-attribute-read-v1")
                            .size(100)
                            .source(source -> source.filter(filter -> filter.includes("key")))
                            .query(query -> query.term(term -> term.field("trace_id")
                                    .value(FieldValue.of(
                                            TraceId.fromUuid(traceId).toHex())))),
                    JsonNode.class);
            response.hits()
                    .hits()
                    .forEach(hit -> result.add(hit.source().get("key").stringValue()));
            return result;
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot read ordinary attribute keys", exception);
        }
    }

    long ordinaryResourceHash(UUID traceId) {
        try {
            refresh("span");
            var response = client.search(
                    search -> search.index("tc-span-read-v1")
                            .size(1)
                            .query(query -> query.term(term -> term.field("trace_id")
                                    .value(FieldValue.of(
                                            TraceId.fromUuid(traceId).toHex())))),
                    JsonNode.class);
            return HexFormat.fromHexDigitsToLong(response.hits()
                    .hits()
                    .getFirst()
                    .source()
                    .get("resource_hash")
                    .stringValue());
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot read ordinary resource hash", exception);
        }
    }

    long ordinaryResourceCountByHash(long resourceHash) {
        try {
            refresh("resource");
            String hex = HexFormat.of().toHexDigits(resourceHash);
            var response = client.search(
                    search -> search.index("tc-resource-read-v1")
                            .size(0)
                            .trackTotalHits(total -> total.enabled(true))
                            .query(query -> query.term(
                                    term -> term.field("resource_hash").value(FieldValue.of(hex)))),
                    JsonNode.class);
            return response.hits().total().value();
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot count ordinary resources", exception);
        }
    }

    long resourceCountByHash(long resourceHash) {
        try {
            refresh("important-resource");
            String hex = HexFormat.of().toHexDigits(resourceHash);
            var response = client.search(
                    search -> search.index("tc-important-resource-v1")
                            .size(0)
                            .trackTotalHits(total -> total.enabled(true))
                            .query(query -> query.term(
                                    term -> term.field("resource_hash").value(FieldValue.of(hex)))),
                    JsonNode.class);
            return response.hits().total().value();
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot count important resources", exception);
        }
    }

    long resourceHash(UUID traceId) {
        try {
            refresh("important-span");
            var response = client.search(
                    search -> search.index("tc-important-span-v1")
                            .size(1)
                            .query(query -> query.term(term -> term.field("trace_id")
                                    .value(FieldValue.of(
                                            TraceId.fromUuid(traceId).toHex())))),
                    JsonNode.class);
            return HexFormat.fromHexDigitsToLong(response.hits()
                    .hits()
                    .getFirst()
                    .source()
                    .get("resource_hash")
                    .stringValue());
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot read important resource hash", exception);
        }
    }

    Instant firstReceivedAt(UUID traceId) {
        return Instant.parse(registry(traceId).get("first_received_at").stringValue());
    }

    Instant lastReceivedAt(UUID traceId) {
        return Instant.parse(registry(traceId).get("last_received_at").stringValue());
    }

    Instant expiresAt(UUID traceId) {
        return Instant.parse(registry(traceId).get("expires_at").stringValue());
    }

    boolean hasErrors(UUID traceId) {
        return registry(traceId).get("has_errors").booleanValue();
    }

    private JsonNode registry(UUID traceId) {
        try {
            var response = client.get(
                    get -> get.index("tc-important-registry-v1")
                            .id(TraceId.fromUuid(traceId).toHex())
                            .routing(TraceId.fromUuid(traceId).toHex())
                            .realtime(true),
                    JsonNode.class);
            if (!response.found()) {
                throw new IllegalStateException("Important registry is missing for " + traceId);
            }
            return response.source();
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot read important registry", exception);
        }
    }

    private void refresh(String family) throws IOException {
        String[] indices = family.startsWith("important-")
                ? new String[] {index(family)}
                : new String[] {"tc-span-read-v1", "tc-attribute-read-v1", "tc-resource-read-v1"};
        client.indices().refresh(refresh -> refresh.index(List.of(indices)).allowNoIndices(true));
    }

    private static String index(String family) {
        return family.startsWith("important-") ? "tc-" + family + "-v1" : "tc-" + family + "-read-v1";
    }
}
