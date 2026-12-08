package ru.aasmc.tracing.collector.query;

import java.io.IOException;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch.core.SearchRequest;
import org.opensearch.client.opensearch.core.SearchResponse;
import org.opensearch.client.transport.OpenSearchTransport;

/** Выполняет заданную запись перед values/group-values запросом, проверяя единый snapshot. */
final class MutatingOpenSearchClient extends OpenSearchClient {

    private static Runnable beforeValues = () -> {};

    MutatingOpenSearchClient(OpenSearchTransport transport) {
        super(transport);
    }

    static void beforeValues(Runnable mutation) {
        beforeValues = mutation;
    }

    static void reset() {
        beforeValues = () -> {};
    }

    @Override
    public <TDocument> SearchResponse<TDocument> search(SearchRequest request, Class<TDocument> documentType)
            throws IOException {
        if (request.source() != null
                && request.source().isFilter()
                && !request.source().filter().includes().contains("end_time")) {
            beforeValues.run();
        }
        return super.search(request, documentType);
    }
}
