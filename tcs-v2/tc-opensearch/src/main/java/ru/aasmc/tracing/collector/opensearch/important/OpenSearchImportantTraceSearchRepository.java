package ru.aasmc.tracing.collector.opensearch.important;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.opensearch.client.json.JsonData;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.SortOrder;
import org.opensearch.client.opensearch._types.query_dsl.Query;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.opensearch.client.opensearch.core.SearchResponse;
import org.opensearch.client.opensearch.core.search.Hit;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchReadSession;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchTraceIdStreams;
import ru.aasmc.tracing.collector.persistence.ImportantTraceFilter;
import ru.aasmc.tracing.collector.persistence.ImportantTraceSearchRepository;
import ru.aasmc.tracing.collector.persistence.ImportantTraceStats;
import ru.aasmc.tracing.collector.persistence.ImportantTraceStatsFilter;
import tools.jackson.databind.JsonNode;

/** Выполняет exact important search через live registry и bounded attribute intersection в одной PIT. */
public final class OpenSearchImportantTraceSearchRepository implements ImportantTraceSearchRepository {

    private static final int STATS_PAGE_SIZE = 1_000;

    private final OpenSearchQueryExecutor executor;
    private final String prefix;
    private final int pageSize;

    /** Создаёт repository с ограниченной страницей каждого composite-курсора. */
    public OpenSearchImportantTraceSearchRepository(OpenSearchQueryExecutor executor, String prefix, int pageSize) {
        if (pageSize < 1) {
            throw new IllegalArgumentException("Important composite page size must be positive");
        }
        this.executor = executor;
        this.prefix = prefix;
        this.pageSize = pageSize;
    }

    /** Объединяет registry cursor и точные attribute курсоры, сохраняя текущий DESC trace ID cursor API. */
    @Override
    public List<TraceId> search(ImportantTraceFilter filter, Instant now, @Nullable TraceId afterTraceId, int limit) {
        List<KeyValue> criteria = filter.criteria().stream().distinct().toList();
        List<String> aliases = new ArrayList<>();
        aliases.add(prefix + "-important-registry-v1");
        if (!criteria.isEmpty()) {
            aliases.add(prefix + "-important-attribute-v1");
        }
        try (OpenSearchReadSession session = executor.open(aliases.toArray(String[]::new))) {
            List<Query> streams = new ArrayList<>();
            streams.add(registryFilter(filter, now));
            criteria.forEach(criterion -> streams.add(Query.of(query -> query.bool(bool -> bool.filter(List.of(
                    index("important-attribute"), term("key", criterion.key()), term("value", criterion.value())))))));
            return OpenSearchTraceIdStreams.intersect(session, streams, afterTraceId, pageSize, limit, SortOrder.Desc);
        }
    }

    /** Читает один registry document на трейс и считает точные totals без cardinality или approximate counters. */
    @Override
    public ImportantTraceStats stats(ImportantTraceStatsFilter filter, Instant now) {
        ImportantTraceFilter registryOnly =
                new ImportantTraceFilter(List.of(), filter.from(), filter.to(), filter.ruleId(), filter.errorsOnly());
        long total = 0;
        long errors = 0;
        try (OpenSearchReadSession session = executor.open(prefix + "-important-registry-v1")) {
            List<FieldValue> after = null;
            while (true) {
                SearchRequest.Builder request = new SearchRequest.Builder()
                        .size(STATS_PAGE_SIZE)
                        .source(source -> source.filter(fields -> fields.includes("trace_id", "has_errors")))
                        .query(registryFilter(registryOnly, now))
                        .sort(sort ->
                                sort.field(field -> field.field("trace_id").order(SortOrder.Asc)));
                if (after != null) {
                    request.searchAfter(after);
                }
                SearchResponse<JsonNode> response = session.search(request, JsonNode.class);
                List<Hit<JsonNode>> hits = response.hits().hits();
                for (Hit<JsonNode> hit : hits) {
                    total++;
                    if (hit.source().get("has_errors").booleanValue()) {
                        errors++;
                    }
                }
                if (hits.size() < STATS_PAGE_SIZE) {
                    return new ImportantTraceStats(total, errors);
                }
                after = hits.getLast().sort();
            }
        }
    }

    /** Строит обязательный LIVE/expires/time фильтр и опциональные rule/errors условия registry. */
    private Query registryFilter(ImportantTraceFilter filter, Instant now) {
        return Query.of(query -> query.bool(bool -> {
            List<Query> required = new ArrayList<>();
            required.add(index("important-registry"));
            required.add(Query.of(
                    q -> q.range(range -> range.field("expires_at").gt(JsonData.of(now.toString())))));
            required.add(Query.of(q -> q.range(range -> range.field("first_received_at")
                    .gte(JsonData.of(filter.from().toString()))
                    .lt(JsonData.of(filter.to().toString())))));
            if (filter.errorsOnly()) {
                required.add(
                        Query.of(q -> q.term(term -> term.field("has_errors").value(FieldValue.of(true)))));
            }
            if (filter.ruleId() != null) {
                required.add(rule(filter.ruleId()));
            }
            return bool.filter(required)
                    .mustNot(Query.of(q -> q.term(
                            term -> term.field("state").value(FieldValue.of(ImportantRegistryDocument.DELETING)))));
        }));
    }

    /** Nested rule filter связывает rule ID с одним сохранённым snapshot, не с текущими настройками. */
    private static Query rule(UUID ruleId) {
        return Query.of(query -> query.nested(nested -> nested.path("rule_matches")
                .query(Query.of(q ->
                        q.term(term -> term.field("rule_matches.rule_id").value(FieldValue.of(ruleId.toString())))))));
    }

    private Query index(String family) {
        return term("_index", prefix + "-" + family + "-v1");
    }

    private static Query term(String field, String value) {
        return Query.of(query -> query.term(term -> term.field(field).value(FieldValue.of(value))));
    }
}
