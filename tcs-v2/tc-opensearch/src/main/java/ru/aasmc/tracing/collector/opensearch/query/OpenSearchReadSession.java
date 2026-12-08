package ru.aasmc.tracing.collector.opensearch.query;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.Semaphore;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.OpenSearchException;
import org.opensearch.client.opensearch._types.ShardStatistics;
import org.opensearch.client.opensearch.core.DeletePitResponse;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.opensearch.client.opensearch.core.SearchResponse;
import org.opensearch.client.opensearch.core.pit.DeletedPit;
import org.opensearch.client.opensearch.core.search.Pit;
import org.opensearch.client.opensearch.core.search.TotalHitsRelation;

/**
 * Короткоживущая сессия одного бизнес-запроса. Все поиски используют один PIT и один snapshot выбранных aliases;
 * идентификатор PIT не покидает адаптер и не попадает в публичные курсоры. После {@link #close()} сессия непригодна,
 * PIT удалён, а permit возвращён исполнителю.
 */
public final class OpenSearchReadSession implements AutoCloseable {

    private final OpenSearchClient client;
    private final OpenSearchQueryExceptionTranslator translator;
    private final String pitId;
    private final String keepAlive;
    private final String timeout;
    private final Semaphore permits;
    private boolean closed;

    OpenSearchReadSession(
            OpenSearchClient client,
            OpenSearchQueryExceptionTranslator translator,
            String pitId,
            String keepAlive,
            String timeout,
            Semaphore permits) {
        this.client = client;
        this.translator = translator;
        this.pitId = pitId;
        this.keepAlive = keepAlive;
        this.timeout = timeout;
        this.permits = permits;
    }

    /**
     * Выполняет поиск строго в текущем PIT. Вызывающий код передаёт builder без index, ignore_unavailable и собственного
     * PIT: client 3.11 не должен сериализовать forbidden ignore_unavailable в PIT search. Ответ принимается только при
     * точном total и полном успешном или пропущенном наборе shards. Timeout и terminated_early отклоняются; единственное
     * исключение — завершённая composite-страница с after_key, где OpenSearch помечает штатный multi-index page boundary.
     *
     * @param request поиск без index и PIT
     * @param documentType тип десериализации _source
     * @return строго проверенный ответ
     * @param <T> тип документа
     */
    public <T> SearchResponse<T> search(SearchRequest.Builder request, Class<T> documentType) {
        ensureOpen();
        SearchRequest original = request.build();
        if (!original.index().isEmpty() || original.pit() != null || original.ignoreUnavailable() != null) {
            throw new IllegalArgumentException("PIT search must not define index, ignore_unavailable or another PIT");
        }
        try {
            SearchResponse<T> response = client.search(
                    original.toBuilder()
                            .pit(Pit.of(p -> p.id(pitId).keepAlive(keepAlive)))
                            .allowPartialSearchResults(false)
                            .timeout(timeout)
                            .trackTotalHits(t -> t.enabled(true))
                            .build(),
                    documentType);
            return strict(response);
        } catch (IOException | OpenSearchException exception) {
            throw translator.translate("search", exception);
        }
    }

    private <T> SearchResponse<T> strict(SearchResponse<T> response) {
        if (response.timedOut()) {
            throw translator.serverTimeout("search");
        }
        requireCompleteShards(response.shards());
        if (response.terminatedEarly() != null && response.terminatedEarly() && !isCompleteCompositePage(response)) {
            throw new IllegalStateException("OpenSearch search terminated early; partial results are forbidden");
        }
        if (response.hits().total() == null || response.hits().total().relation() != TotalHitsRelation.Eq) {
            throw new IllegalStateException("OpenSearch search did not return exact total hits");
        }
        return response;
    }

    private static boolean isCompleteCompositePage(SearchResponse<?> response) {
        return response.aggregations().values().stream()
                .anyMatch(aggregate ->
                        aggregate.isComposite() && aggregate.composite().afterKey() != null);
    }

    static void requireCompleteShards(ShardStatistics shards) {
        int skipped = shards.skipped() == null ? 0 : shards.skipped();
        if (shards.failed() != 0 || !shards.failures().isEmpty() || shards.successful() != shards.total()) {
            String reasons = shards.failures().stream()
                    .map(failure ->
                            failure.reason().type() + ": " + failure.reason().reason())
                    .distinct()
                    .reduce((left, right) -> left + "; " + right)
                    .orElse("total=" + shards.total() + ", successful=" + shards.successful() + ", skipped=" + skipped
                            + ", failed=" + shards.failed());
            throw new IllegalStateException(
                    "OpenSearch shards are failed or incomplete; partial results are forbidden: " + reasons);
        }
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("OpenSearch read session is already closed");
        }
    }

    /**
     * Удаляет PIT и возвращает permit ровно один раз. Неподтверждённое удаление является ошибкой: молчаливо принять
     * его означало бы оставить серверный контекст до истечения keep_alive. Применение try-with-resources сохраняет
     * ошибку удаления как suppressed, если основное чтение тоже завершилось неуспешно.
     */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            DeletePitResponse response = client.deletePit(d -> d.pitId(pitId));
            List<DeletedPit> deleted = response.pits().stream()
                    .filter(pit -> pitId.equals(pit.pitId()) && Boolean.TRUE.equals(pit.successful()))
                    .toList();
            if (deleted.size() != 1) {
                throw new IllegalStateException("OpenSearch did not confirm PIT deletion");
            }
        } catch (IOException exception) {
            throw translator.cleanupFailure(exception);
        } finally {
            permits.release();
        }
    }
}
