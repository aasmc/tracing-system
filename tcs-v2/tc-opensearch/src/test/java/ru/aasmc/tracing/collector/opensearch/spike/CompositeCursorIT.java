package ru.aasmc.tracing.collector.opensearch.spike;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.opensearch.spike.OpenSearchCompatibilityIT.client;
import static ru.aasmc.tracing.collector.opensearch.spike.OpenSearchCompatibilityIT.createPit;
import static ru.aasmc.tracing.collector.opensearch.spike.OpenSearchCompatibilityIT.deletePitAndVerify;
import static ru.aasmc.tracing.collector.opensearch.spike.OpenSearchCompatibilityIT.strictSearch;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.json.JsonData;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.Refresh;
import org.opensearch.client.opensearch._types.SortOrder;
import org.opensearch.client.opensearch._types.aggregations.CompositeAggregate;
import org.opensearch.client.opensearch._types.aggregations.CompositeAggregation;
import org.opensearch.client.opensearch._types.aggregations.CompositeAggregationSource;
import org.opensearch.client.opensearch._types.aggregations.CompositeBucket;
import org.opensearch.client.opensearch._types.mapping.DynamicMapping;
import org.opensearch.client.opensearch.core.BulkResponse;
import org.opensearch.client.opensearch.core.CreatePitResponse;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.opensearch.client.opensearch.core.SearchResponse;
import org.opensearch.client.opensearch.core.bulk.BulkOperation;
import org.opensearch.client.opensearch.core.search.Pit;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

class CompositeCursorIT {

    private static final ObjectMapper JSON3 = new ObjectMapper();
    private static final int PAGE_SIZE = 3;
    private static final Criterion PAGE_VISIBLE = new Criterion("contract.page", "visible");
    private static final Criterion LOGIN_SUCCESS = new Criterion("contract.login", "success");
    private static final List<String> PAGE_TRACES = List.of(
            "ffffffffffffffffffffffffffffffff",
            "e0000000000000000000000000000000",
            "80000000000000000000000000000000",
            "7fffffffffffffffffffffffffffffff",
            "40000000000000000000000000000000",
            "20000000000000000000000000000000",
            "00000000000000000000000000000002",
            "00000000000000000000000000000001");
    private static final List<String> LOGIN_TRACES = List.of(
            "ffffffffffffffffffffffffffffffff",
            "d0000000000000000000000000000000",
            "80000000000000000000000000000000",
            "40000000000000000000000000000000",
            "30000000000000000000000000000000",
            "00000000000000000000000000000002");

    private final List<String> indices = new ArrayList<>();

    @BeforeAll
    static void startCluster() {
        OpenSearchCompatibilityIT.startSharedCluster();
    }

    @AfterEach
    void deleteIndices() throws IOException {
        client().indices().delete(d -> d.index(indices).ignoreUnavailable(true));
        indices.clear();
    }

    @Test
    @DisplayName("Composite DESC и after_key дают точные страницы и k-way пересечение без дублей и пропусков")
    void given_twoCriteriaAndExactPageBoundary_when_compositeCursorUsed_then_noDuplicatesGapsOrHiddenTruncation()
            throws IOException {
        String index = "spike-composite";
        String alias = "spike-composite-alias";
        indices.add(index);
        client().indices()
                .create(c -> c.index(index)
                        .aliases(alias, a -> a)
                        .settings(s -> s.numberOfShards(1).numberOfReplicas(0))
                        .mappings(m -> m.dynamic(DynamicMapping.Strict)
                                .properties("key", p -> p.keyword(k -> k))
                                .properties("value", p -> p.keyword(k -> k))
                                .properties("trace_id", p -> p.keyword(k -> k))
                                .properties("span_id", p -> p.keyword(k -> k))
                                .properties("received_at", p -> p.date(d -> d.format("epoch_millis")))
                                .properties("start_time", p -> p.dateNanos(d -> d))
                                .properties("ignored", p -> p.object(o -> o.dynamic(DynamicMapping.False)))));
        seedCriteria(index);

        CreatePitResponse pit = createPit(alias);
        try {
            CompositeCursor allPages = new CompositeCursor(PAGE_VISIBLE, pit.pitId(), 16);
            DrainResult pageDrain = drain(allPages);
            assertThat(pageDrain.values())
                    .containsExactlyElementsOf(PAGE_TRACES)
                    .doesNotHaveDuplicates();
            assertThat(pageDrain.nonEmptyPages()).isEqualTo(3);
            assertThat(pageDrain.totalPagesIncludingEmpty()).isEqualTo(4);
            assertThat(pageDrain.bucketDocumentCount()).isEqualTo(16);

            CompositeCursor exactBoundary = new CompositeCursor(LOGIN_SUCCESS, pit.pitId(), 6);
            DrainResult exactDrain = drain(exactBoundary);
            assertThat(exactDrain.values())
                    .containsExactlyElementsOf(LOGIN_TRACES)
                    .doesNotHaveDuplicates();
            assertThat(exactDrain.nonEmptyPages()).isEqualTo(2);
            assertThat(exactDrain.totalPagesIncludingEmpty()).isEqualTo(3);
            assertThat(exactDrain.bucketDocumentCount()).isEqualTo(6);

            List<Criterion> criteria =
                    List.copyOf(new LinkedHashSet<>(List.of(PAGE_VISIBLE, PAGE_VISIBLE, LOGIN_SUCCESS)));
            assertThat(criteria).containsExactly(PAGE_VISIBLE, LOGIN_SUCCESS);
            List<CompositeCursor> cursors = criteria.stream()
                    .map(criterion ->
                            new CompositeCursor(criterion, pit.pitId(), criterion.equals(PAGE_VISIBLE) ? 16 : 6))
                    .toList();
            List<String> intersection = intersect(cursors);
            assertThat(intersection)
                    .containsExactly(
                            "ffffffffffffffffffffffffffffffff",
                            "80000000000000000000000000000000",
                            "40000000000000000000000000000000",
                            "00000000000000000000000000000002")
                    .doesNotHaveDuplicates();
            assertThat(cursors)
                    .allSatisfy(cursor -> assertThat(cursor.currentPage).hasSizeLessThanOrEqualTo(PAGE_SIZE));
        } finally {
            deletePitAndVerify(pit.pitId());
        }
    }

    private static DrainResult drain(CompositeCursor cursor) throws IOException {
        List<String> values = new ArrayList<>();
        long documentCount = 0;
        int nonEmptyPages = 0;
        int pages = 0;
        while (cursor.hasNext()) {
            values.add(cursor.next());
        }
        for (long count : cursor.pageDocumentCounts) {
            documentCount += count;
        }
        for (int size : cursor.pageSizes) {
            pages++;
            if (size > 0) {
                nonEmptyPages++;
            }
        }
        return new DrainResult(values, documentCount, nonEmptyPages, pages);
    }

    private static List<String> intersect(List<CompositeCursor> cursors) throws IOException {
        List<String> matches = new ArrayList<>();
        while (true) {
            String candidate = null;
            for (CompositeCursor cursor : cursors) {
                String head = cursor.peek();
                if (head == null) {
                    return matches;
                }
                if (candidate == null || head.compareTo(candidate) > 0) {
                    candidate = head;
                }
            }
            boolean allEqual = true;
            for (CompositeCursor cursor : cursors) {
                while (cursor.peek() != null && cursor.peek().compareTo(candidate) > 0) {
                    cursor.next();
                }
                if (!candidate.equals(cursor.peek())) {
                    allEqual = false;
                }
            }
            for (CompositeCursor cursor : cursors) {
                if (candidate.equals(cursor.peek())) {
                    cursor.next();
                }
            }
            if (allEqual) {
                matches.add(candidate);
            }
        }
    }

    private static void seedCriteria(String index) throws IOException {
        List<BulkOperation> operations = new ArrayList<>();
        int id = 0;
        for (String traceId : PAGE_TRACES) {
            for (int duplicate = 0; duplicate < 2; duplicate++) {
                operations.add(createOperation(index, "doc-" + id++, PAGE_VISIBLE, traceId, duplicate));
            }
        }
        for (String traceId : LOGIN_TRACES) {
            operations.add(createOperation(index, "doc-" + id++, LOGIN_SUCCESS, traceId, 0));
        }
        BulkResponse response = client().bulk(b -> b.operations(operations).refresh(Refresh.WaitFor));
        assertThat(response.errors()).isFalse();
        assertThat(response.items()).hasSize(22);
        response.items().forEach(item -> {
            assertThat(item.status()).isEqualTo(201);
            assertThat(item.error()).isNull();
        });
    }

    private static BulkOperation createOperation(
            String index, String id, Criterion criterion, String traceId, int duplicate) {
        ObjectNode document = JSON3.createObjectNode()
                .put("key", criterion.key())
                .put("value", criterion.value())
                .put("trace_id", traceId)
                .put("span_id", "%016x".formatted(id.hashCode() & 0xffffffffL))
                .put("received_at", 1_500)
                .put("start_time", "2026-01-01T00:00:00.123456789Z");
        document.putObject("ignored").put("duplicate", duplicate);
        return BulkOperation.of(b -> b.create(c -> c.index(index).id(id).document(document)));
    }

    private record Criterion(String key, String value) {}

    private record DrainResult(
            List<String> values, long bucketDocumentCount, int nonEmptyPages, int totalPagesIncludingEmpty) {}

    private static final class CompositeCursor {
        private final Criterion criterion;
        private final String pitId;
        private final long expectedDocuments;
        private final Deque<String> currentPage = new ArrayDeque<>();
        private final List<Integer> pageSizes = new ArrayList<>();
        private final List<Long> pageDocumentCounts = new ArrayList<>();
        private Map<String, FieldValue> afterKey;
        private boolean exhausted;

        private CompositeCursor(Criterion criterion, String pitId, long expectedDocuments) {
            this.criterion = criterion;
            this.pitId = pitId;
            this.expectedDocuments = expectedDocuments;
        }

        private String peek() throws IOException {
            ensurePage();
            return currentPage.peekFirst();
        }

        private String next() throws IOException {
            ensurePage();
            return currentPage.removeFirst();
        }

        private boolean hasNext() throws IOException {
            return peek() != null;
        }

        private void ensurePage() throws IOException {
            if (!currentPage.isEmpty() || exhausted) {
                return;
            }
            CompositeAggregation.Builder composite = new CompositeAggregation.Builder()
                    .size(PAGE_SIZE)
                    .sources(List.of(Map.of(
                            "trace_id",
                            CompositeAggregationSource.of(
                                    s -> s.terms(t -> t.field("trace_id").order(SortOrder.Desc))))));
            if (afterKey != null) {
                composite.after(afterKey);
            }
            SearchRequest.Builder request = new SearchRequest.Builder()
                    .pit(Pit.of(p -> p.id(pitId).keepAlive("1m")))
                    .allowPartialSearchResults(false)
                    .timeout("10s")
                    .trackTotalHits(t -> t.enabled(true))
                    .size(0)
                    .query(q ->
                            q.bool(b -> b.filter(f -> f.term(t -> t.field("key").value(FieldValue.of(criterion.key()))))
                                    .filter(f -> f.term(t -> t.field("value").value(FieldValue.of(criterion.value()))))
                                    .filter(f -> f.range(r -> r.field("received_at")
                                            .gte(JsonData.of(1_000))
                                            .lt(JsonData.of(2_000))))))
                    .aggregations("traces", a -> a.composite(composite.build()));
            SearchResponse<Void> response =
                    strictSearch(client().search(request.build(), Void.class), expectedDocuments);
            CompositeAggregate aggregate = response.aggregations().get("traces").composite();
            int pageSize = aggregate.buckets().array().size();
            long pageDocuments = 0;
            for (CompositeBucket bucket : aggregate.buckets().array()) {
                currentPage.addLast(bucket.key().get("trace_id").stringValue());
                pageDocuments += bucket.docCount();
            }
            pageSizes.add(pageSize);
            pageDocumentCounts.add(pageDocuments);
            afterKey = aggregate.afterKey();
            if (currentPage.isEmpty()) {
                exhausted = true;
            }
        }
    }
}
