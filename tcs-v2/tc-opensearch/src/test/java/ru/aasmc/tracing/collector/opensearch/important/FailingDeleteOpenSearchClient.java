package ru.aasmc.tracing.collector.opensearch.important;

import java.io.IOException;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.Refresh;
import org.opensearch.client.opensearch.generic.OpenSearchGenericClient;
import org.opensearch.client.opensearch.generic.Request;
import org.opensearch.client.opensearch.generic.Response;
import org.opensearch.client.transport.OpenSearchTransport;
import tools.jackson.databind.node.ObjectNode;

/** Моделирует сбой последнего DELETE или появление нового LIVE перед ним после реальных child deletes. */
final class FailingDeleteOpenSearchClient extends OpenSearchClient {

    private final OpenSearchTransport transport;
    private final OpenSearchClient client;
    private final OpenSearchGenericClient delegate;
    private final String prefix;
    private final String registryFragment;
    private boolean fail;
    private boolean recreateLive;
    private int childDeletes;
    private int registryReads;

    FailingDeleteOpenSearchClient(OpenSearchTransport transport, OpenSearchClient client, String prefix) {
        super(transport);
        this.transport = transport;
        this.client = client;
        this.delegate = client.generic();
        this.prefix = prefix;
        this.registryFragment = "/" + prefix + "-important-registry-v1/_doc/";
    }

    void failRegistryDelete() {
        fail = true;
    }

    void allowRegistryDelete() {
        fail = false;
    }

    void recreateLiveBeforeRegistryDelete() {
        recreateLive = true;
    }

    @Override
    public OpenSearchGenericClient generic() {
        return new OpenSearchGenericClient(transport) {
            @Override
            public Response execute(Request request) throws IOException {
                if (fail
                        && request.getMethod().equals("DELETE")
                        && request.getEndpoint().startsWith(registryFragment)) {
                    throw new IOException("Injected registry delete failure");
                }
                if (recreateLive
                        && request.getMethod().equals("GET")
                        && request.getEndpoint().startsWith(registryFragment)
                        && childDeletes == 3
                        && ++registryReads == 2) {
                    recreateLive(request.getEndpoint().substring(registryFragment.length()));
                }
                Response response = delegate.execute(request);
                if (recreateLive
                        && request.getMethod().equals("POST")
                        && request.getEndpoint().endsWith("/_delete_by_query")) {
                    childDeletes++;
                }
                return response;
            }
        };
    }

    private void recreateLive(String traceId) throws IOException {
        String indexName = prefix + "-important-registry-v1";
        var current = client.get(
                get -> get.index(indexName).id(traceId).routing(traceId).realtime(true), ObjectNode.class);
        ObjectNode source = current.source();
        source.put("state", "LIVE");
        source.put("expires_at", OpenSearchImportantFixture.NOW.plusSeconds(60).toString());
        source.remove("deleting_since");
        source.remove("deletion_fencing_token");
        source.put("content_hash", ImportantDocuments.hash(source));
        client.index(request -> request.index(indexName)
                .id(traceId)
                .routing(traceId)
                .document(source)
                .refresh(Refresh.True));
    }
}
