package ru.aasmc.tracing.collector.query;

import java.io.IOException;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.Conflicts;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.Refresh;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/** Сценарное удаление ordinary trace из обоих families с проверкой конфликтов и refresh. */
final class OpenSearchOrdinaryFixture {

    private final OpenSearchClient client;

    OpenSearchOrdinaryFixture(OpenSearchClient client) {
        this.client = client;
    }

    /** Делает production important Bulk/search видимыми немедленно только в маленьких функциональных тестах. */
    void refreshImportant() {
        try {
            client.indices().refresh(refresh -> refresh.index("tc-important-*-v1"));
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot refresh important OpenSearch fixture", exception);
        }
    }

    void delete(TraceId traceId) {
        try {
            var response = client.deleteByQuery(delete -> delete.index("tc-span-read-v1", "tc-attribute-read-v1")
                    .query(query -> query.term(term -> term.field("trace_id").value(FieldValue.of(traceId.toHex()))))
                    .conflicts(Conflicts.Abort)
                    .refresh(Refresh.True));
            if (!response.failures().isEmpty()) {
                throw new IllegalStateException("Cannot delete ordinary trace from OpenSearch");
            }
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot delete ordinary trace from OpenSearch", exception);
        }
    }
}
