package ru.aasmc.tracing.collector.opensearch.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.ShardStatistics;
import org.opensearch.client.opensearch.core.CreatePitRequest;
import org.opensearch.client.opensearch.core.CreatePitResponse;
import org.opensearch.client.opensearch.core.DeletePitRequest;
import org.opensearch.client.opensearch.core.DeletePitResponse;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.opensearch.client.opensearch.core.SearchResponse;
import org.opensearch.client.opensearch.core.pit.DeletedPit;
import org.opensearch.client.opensearch.core.search.TotalHitsRelation;
import org.opensearch.client.util.ObjectBuilder;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.test.context.ContextConfiguration;
import ru.aasmc.tracing.collector.opensearch.schema.IndexNames;
import ru.aasmc.tracing.testinfra.OpenSearchTestContextInitializer;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;
import ru.aasmc.tracing.testinfra.it.OpenSearchTestApplication;

@TcIntegrationTest
@ContextConfiguration(classes = OpenSearchTestApplication.class, initializers = OpenSearchTestContextInitializer.class)
class OpenSearchQueryExecutorIT {

    private final OpenSearchClient client;
    private OpenSearchQueryFixture fixture;

    OpenSearchQueryExecutorIT(OpenSearchClient client) {
        this.client = client;
    }

    @BeforeEach
    void setUp() throws Exception {
        fixture = new OpenSearchQueryFixture(client, "tc-test-os-executor", 2);
    }

    @AfterEach
    void cleanUp() throws Exception {
        fixture.close();
    }

    @Test
    @DisplayName("PIT создаётся на точных aliases и удаляется после успеха и ошибки бизнес-работы")
    void given_businessWork_when_sessionCloses_then_pitAlwaysDeleted() throws Exception {
        try (OpenSearchReadSession session =
                fixture.executor.open("tc-test-os-executor-span-read-v1", "tc-test-os-executor-attribute-read-v1")) {
            SearchResponse<Void> response =
                    session.search(new SearchRequest.Builder().size(0).query(q -> q.matchAll(m -> m)), Void.class);
            assertThat(response.hits().total().value()).isZero();
            assertThat(response.shards().failed()).isZero();
            assertThat(fixture.activePits()).isOne();
        }
        assertThat(fixture.activePits()).isZero();

        assertThatThrownBy(() -> {
                    try (OpenSearchReadSession session = fixture.executor.open("tc-test-os-executor-span-read-v1")) {
                        session.search(new SearchRequest.Builder().size(0).query(q -> q.matchAll(m -> m)), Void.class);
                        throw new IllegalArgumentException("business failure");
                    }
                })
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(fixture.activePits()).isZero();
    }

    @Test
    @DisplayName("удаление index во время PIT paging не превращается в успешный частичный ответ")
    void given_indexDeletedDuringPaging_when_nextSearch_then_partialShardFailureRejectedAndPitClosed()
            throws Exception {
        String resourceIndex = IndexNames.bucket("tc-test-os-executor-resource-v1-", OpenSearchQueryFixture.NOW)
                .name();
        try (OpenSearchReadSession session =
                fixture.executor.open("tc-test-os-executor-span-read-v1", "tc-test-os-executor-resource-read-v1")) {
            session.search(new SearchRequest.Builder().size(1).query(q -> q.matchAll(m -> m)), Void.class);
            client.indices().delete(delete -> delete.index(resourceIndex));

            assertThatThrownBy(() -> session.search(
                            new SearchRequest.Builder().size(1).query(q -> q.matchAll(m -> m)), Void.class))
                    .isInstanceOf(RuntimeException.class);
        }
        assertThat(fixture.activePits()).isZero();
    }

    @Test
    @DisplayName("server timed_out отображается в QueryTimeoutException, deletePit выполняется")
    void given_serverTimeout_when_strictSearch_then_timeoutAndPitDeleted() throws Exception {
        OpenSearchClient mocked = mock(OpenSearchClient.class);
        stubPit(mocked);
        stubSearch(mocked, searchResponse(true, shards(1, 1, 0)));
        OpenSearchQueryExecutor executor = new OpenSearchQueryExecutor(mocked, Duration.ofSeconds(1), 1);

        try (OpenSearchReadSession session = executor.open("tc-span-read-v1")) {
            assertThatThrownBy(() -> session.search(
                            new SearchRequest.Builder().size(0).query(q -> q.matchAll(m -> m)), Void.class))
                    .isInstanceOf(QueryTimeoutException.class);
        }
        verify(mocked).deletePit(anyDeletePit());
    }

    @Test
    @DisplayName("golden partial shard failure отклоняется даже при HTTP 200")
    void given_partialShardFailure_when_strictSearch_then_errorAndPitDeleted() throws Exception {
        OpenSearchClient mocked = mock(OpenSearchClient.class);
        stubPit(mocked);
        stubSearch(mocked, searchResponse(false, shards(2, 1, 1)));
        OpenSearchQueryExecutor executor = new OpenSearchQueryExecutor(mocked, Duration.ofSeconds(1), 1);

        try (OpenSearchReadSession session = executor.open("tc-span-read-v1")) {
            assertThatThrownBy(() -> session.search(
                            new SearchRequest.Builder().size(0).query(q -> q.matchAll(m -> m)), Void.class))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("partial results are forbidden");
        }
        verify(mocked).deletePit(anyDeletePit());
    }

    @SuppressWarnings("unchecked")
    private static void stubSearch(OpenSearchClient client, SearchResponse<Void> response) throws Exception {
        doReturn(response).when(client).search(any(SearchRequest.class), any(Class.class));
    }

    private static void stubPit(OpenSearchClient client) throws Exception {
        when(client.createPit(anyCreatePit()))
                .thenReturn(CreatePitResponse.of(
                        p -> p.pitId("pit-id").creationTime(1).shards(shards(1, 1, 0))));
        when(client.deletePit(anyDeletePit()))
                .thenReturn(DeletePitResponse.of(
                        d -> d.pits(List.of(DeletedPit.of(p -> p.pitId("pit-id").successful(true))))));
    }

    private static Function<CreatePitRequest.Builder, ObjectBuilder<CreatePitRequest>> anyCreatePit() {
        return any();
    }

    private static Function<DeletePitRequest.Builder, ObjectBuilder<DeletePitRequest>> anyDeletePit() {
        return any();
    }

    private static ShardStatistics shards(int total, int successful, int failed) {
        return ShardStatistics.of(
                s -> s.total(total).successful(successful).failed(failed).skipped(0));
    }

    private static SearchResponse<Void> searchResponse(boolean timedOut, ShardStatistics shards) {
        return SearchResponse.searchResponseOf(s -> s.took(1)
                .timedOut(timedOut)
                .terminatedEarly(false)
                .shards(shards)
                .hits(h ->
                        h.total(t -> t.relation(TotalHitsRelation.Eq).value(0)).hits(List.of())));
    }
}
