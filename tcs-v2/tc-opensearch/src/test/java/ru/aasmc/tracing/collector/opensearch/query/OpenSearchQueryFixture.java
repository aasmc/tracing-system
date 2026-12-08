package ru.aasmc.tracing.collector.opensearch.query;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.opensearch.client.opensearch.OpenSearchClient;
import ru.aasmc.tracing.collector.opensearch.schema.IndexNames;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchIndexRepository;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchSchemaProvisioner;
import ru.aasmc.tracing.collector.opensearch.write.OpenSearchSpanBatchWriter;
import ru.aasmc.tracing.collector.persistence.IngestBatch;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequest;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequestRepository;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.testinfra.OpenSearchProbe;

/** Общая маленькая fixture: настоящие provisioning/writer и принудительный refresh только в тесте. */
final class OpenSearchQueryFixture implements AutoCloseable {

    static final Instant NOW = Instant.parse("2040-01-01T00:05:00Z");
    static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    final OpenSearchClient client;
    final String prefix;
    final OpenSearchQueryExecutor executor;
    final OpenSearchTraceReader traces;
    final OpenSearchTraceSummaryRepository summaries;
    final OpenSearchTraceAttributeLinks links;
    final OpenSearchAttributeSearchRepository search;
    final OpenSearchAttributeKeyRepository keys;

    private final OpenSearchProbe probe;
    private final OpenSearchIndexRepository indices;
    private final SpanBatchWriter writer;
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final Set<ResourceKey> writtenResources = new HashSet<>();

    OpenSearchQueryFixture(OpenSearchClient client, String prefix, int aggregationPageSize) throws IOException {
        this.client = client;
        this.prefix = prefix;
        probe = new OpenSearchProbe(client);
        probe.reset(prefix);
        new OpenSearchSchemaProvisioner(client, prefix, CLOCK).provision();
        indices = new OpenSearchIndexRepository(client, prefix);
        executor = new OpenSearchQueryExecutor(client, Duration.ofSeconds(5), 4);
        traces = new OpenSearchTraceReader(client, executor, prefix);
        summaries = new OpenSearchTraceSummaryRepository(executor, prefix);
        links = new OpenSearchTraceAttributeLinks(executor, prefix);
        search = new OpenSearchAttributeSearchRepository(executor, prefix, aggregationPageSize);
        keys = new OpenSearchAttributeKeyRepository(executor, prefix, aggregationPageSize);
        writer = new OpenSearchSpanBatchWriter(
                client,
                new NoOpWorkRequests(),
                prefix,
                registry,
                (hash, bucket) -> !writtenResources.contains(new ResourceKey(hash, bucket)));
    }

    void write(IngestBatch batch) throws IOException {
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
                        IndexNames.bucket(prefix + "-resource-v1-", span.receivedAt())
                                .lowerBound())));
        client.indices().refresh(refresh -> refresh.index(prefix + "-*-read-v1"));
    }

    long activePits() {
        try {
            return probe.allPits().pits().size();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    @Override
    public void close() throws IOException {
        probe.reset(prefix);
        registry.close();
    }

    private record ResourceKey(long hash, Instant bucket) {}

    private static final class NoOpWorkRequests implements OperationWorkRequestRepository {
        @Override
        public void request(Collection<UUID> traceIds, Instant now) {}

        @Override
        public List<OperationWorkRequest> nextPending(int limit) {
            return List.of();
        }

        @Override
        public void markProcessed(OperationWorkRequest request) {}

        @Override
        public void requeueLiveTraces(Instant now) {}

        @Override
        public void deleteCompletedBefore(Instant cutoff) {}
    }
}
