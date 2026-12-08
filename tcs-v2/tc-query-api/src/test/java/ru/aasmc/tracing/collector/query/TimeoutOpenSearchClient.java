package ru.aasmc.tracing.collector.query;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.ShardStatistics;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.opensearch.client.opensearch.core.SearchResponse;
import org.opensearch.client.opensearch.core.search.TotalHitsRelation;
import org.opensearch.client.transport.OpenSearchTransport;

/** Включаемый только в одном тесте client, возвращающий server timed_out без частичных документов. */
final class TimeoutOpenSearchClient extends OpenSearchClient {

    private static final AtomicBoolean TIMEOUT = new AtomicBoolean();

    TimeoutOpenSearchClient(OpenSearchTransport transport) {
        super(transport);
    }

    static void timeoutSearches() {
        TIMEOUT.set(true);
    }

    static void reset() {
        TIMEOUT.set(false);
    }

    @Override
    public <TDocument> SearchResponse<TDocument> search(SearchRequest request, Class<TDocument> documentType)
            throws IOException {
        if (!TIMEOUT.get()) {
            return super.search(request, documentType);
        }
        return SearchResponse.searchResponseOf(response -> response.took(1)
                .timedOut(true)
                .terminatedEarly(false)
                .shards(ShardStatistics.of(
                        shards -> shards.total(1).successful(1).failed(0).skipped(0)))
                .hits(hits -> hits.total(
                                total -> total.relation(TotalHitsRelation.Eq).value(0))
                        .hits(List.of())));
    }
}
