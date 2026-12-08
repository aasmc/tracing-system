package ru.aasmc.tracing.collector.opensearch.query;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import org.opensearch.client.json.JsonData;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.query_dsl.Query;
import ru.aasmc.tracing.collector.opensearch.schema.IndexNames;

/** Общие безопасные имена aliases и конструкторы точных условий ordinary чтения. */
public final class OpenSearchQueries {

    private OpenSearchQueries() {}

    public static String alias(String prefix, String family) {
        return family.startsWith("important-") ? prefix + "-" + family + "-v1" : prefix + "-" + family + "-read-v1";
    }

    static FieldValue value(String value) {
        return FieldValue.of(value);
    }

    static Query term(String field, String value) {
        return Query.of(q -> q.term(t -> t.field(field).value(value(value))));
    }

    static Query terms(String field, Collection<String> values) {
        return Query.of(q -> q.terms(t -> t.field(field)
                .terms(v ->
                        v.value(values.stream().map(OpenSearchQueries::value).toList()))));
    }

    static Query range(String field, Instant from, Instant to) {
        return Query.of(q ->
                q.range(r -> r.field(field).gte(JsonData.of(from.toString())).lt(JsonData.of(to.toString()))));
    }

    static Query receivedAtLeast(Instant receivedFrom) {
        return Query.of(q -> q.range(r -> r.field("received_at").gte(JsonData.of(receivedFrom.toString()))));
    }

    static Query and(Query... filters) {
        return Query.of(q -> q.bool(b -> b.filter(List.of(filters))));
    }

    public static Query family(String prefix, String family) {
        if (family.startsWith("important-")) {
            return Query.of(q -> q.term(t -> t.field("_index").value(value(prefix + "-" + family + "-v1"))));
        }
        return Query.of(q -> q.wildcard(w -> w.field("_index").value(prefix + "-" + family + "-v1-*")));
    }

    static List<String> concreteBuckets(
            String prefix, String family, Collection<Instant> receivedAt, Duration bucketDuration) {
        String indexPrefix = prefix + "-" + family + "-v1-";
        return receivedAt.stream()
                .map(instant ->
                        IndexNames.bucket(indexPrefix, instant, bucketDuration).name())
                .distinct()
                .sorted()
                .toList();
    }
}
