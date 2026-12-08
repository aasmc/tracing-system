package ru.aasmc.tracing.collector.query;

import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.opensearch.client.opensearch.OpenSearchClient;
import ru.aasmc.tracing.collector.opensearch.schema.IndexNames;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchIndexRepository;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchSchemaProvisioner;
import ru.aasmc.tracing.collector.opensearch.write.OpenSearchSpanBatchWriter;
import ru.aasmc.tracing.collector.persistence.IngestBatch;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequestRepository;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;

/** Тестовая fixture: настоящие provisioning/writer и refresh только для детерминированных чтений. */
final class OpenSearchQueryFixtureWriter implements SpanBatchWriter {

    private final OpenSearchClient client;
    private final OpenSearchSchemaProvisioner schema;
    private final OpenSearchIndexRepository indices;
    private final OpenSearchSpanBatchWriter writer;
    private final Set<ResourceKey> writtenResources = new HashSet<>();
    private boolean initialized;

    OpenSearchQueryFixtureWriter(
            OpenSearchClient client, OperationWorkRequestRepository workRequests, MeterRegistry registry, Clock clock) {
        this.client = client;
        schema = new OpenSearchSchemaProvisioner(client, "tc", clock);
        indices = new OpenSearchIndexRepository(client, "tc");
        writer = new OpenSearchSpanBatchWriter(
                client,
                workRequests,
                "tc",
                registry,
                (hash, bucket) -> !writtenResources.contains(new ResourceKey(hash, bucket)));
    }

    @Override
    public void write(IngestBatch batch) {
        initialize();
        if (!batch.spans().isEmpty()) {
            Instant from = batch.spans().getFirst().receivedAt();
            Instant until = from;
            for (var span : batch.spans()) {
                from = span.receivedAt().isBefore(from) ? span.receivedAt() : from;
                until = span.receivedAt().isAfter(until) ? span.receivedAt() : until;
            }
            for (String family : List.of("span", "attribute", "resource")) {
                indices.ensureBuckets(family, from, until);
                indices.reconcileReadAlias(
                        family,
                        indices.ordinaryBuckets(family).stream()
                                .map(bucket -> bucket.name())
                                .collect(Collectors.toSet()));
            }
        }
        writer.write(batch);
        batch.spans()
                .forEach(span -> writtenResources.add(new ResourceKey(
                        span.resourceHash(),
                        IndexNames.bucket("tc-resource-v1-", span.receivedAt()).lowerBound())));
        refresh();
    }

    void reset() {
        writtenResources.clear();
    }

    private synchronized void initialize() {
        if (!initialized) {
            schema.provision();
            initialized = true;
        }
    }

    private void refresh() {
        try {
            client.indices().refresh(refresh -> refresh.index("tc-*-read-v1"));
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private record ResourceKey(long hash, Instant bucket) {}
}
