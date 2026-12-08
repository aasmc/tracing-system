package ru.aasmc.tracing.collector.opensearch.important;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.Conflicts;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.Refresh;
import org.opensearch.client.opensearch.generic.Requests;
import org.opensearch.client.opensearch.generic.Response;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.opensearch.query.OpenSearchQueryExecutor;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchIndexRepository;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchSchemaProvisioner;
import ru.aasmc.tracing.collector.opensearch.write.OpenSearchSpanBatchWriter;
import ru.aasmc.tracing.collector.persistence.IngestBatch;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequest;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequestRepository;
import ru.aasmc.tracing.testinfra.OpenSearchProbe;
import tools.jackson.databind.JsonNode;

/** Маленькая fixture production ordinary/important writers с явным refresh только между шагами теста. */
final class OpenSearchImportantFixture implements AutoCloseable {

    static final Instant DAY = Instant.parse("2041-01-01T00:00:00Z");
    static final Instant NOW = DAY.plus(Duration.ofHours(1));
    static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    final OpenSearchClient client;
    final String prefix;
    final OpenSearchQueryExecutor executor;
    final OpenSearchImportantTraceWriter writer;
    final OpenSearchImportantTraceMetadataRepository metadata;
    final OpenSearchImportantTraceReader reader;
    final OpenSearchImportantTraceSummaryRepository summaries;
    final OpenSearchImportantTraceAttributeLinks links;
    final OpenSearchImportantTraceSearchRepository search;
    final OpenSearchImportantTraceMaintenanceRepository maintenance;

    private final OpenSearchProbe probe;
    private final OpenSearchIndexRepository indices;
    private final OpenSearchSpanBatchWriter ordinary;
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    OpenSearchImportantFixture(OpenSearchClient client, String prefix) throws IOException {
        this.client = client;
        this.prefix = prefix;
        probe = new OpenSearchProbe(client);
        probe.reset(prefix);
        new OpenSearchSchemaProvisioner(client, prefix, CLOCK).provision();
        indices = new OpenSearchIndexRepository(client, prefix);
        executor = new OpenSearchQueryExecutor(client, Duration.ofSeconds(5), 4);
        writer = new OpenSearchImportantTraceWriter(client, executor, new NoOpWorkRequests(), meters, prefix);
        metadata = new OpenSearchImportantTraceMetadataRepository(client, prefix);
        reader = new OpenSearchImportantTraceReader(executor, metadata, CLOCK, prefix);
        summaries = new OpenSearchImportantTraceSummaryRepository(executor, metadata, CLOCK, prefix);
        links = new OpenSearchImportantTraceAttributeLinks(executor, metadata, CLOCK, prefix);
        search = new OpenSearchImportantTraceSearchRepository(executor, prefix, 2);
        maintenance = new OpenSearchImportantTraceMaintenanceRepository(client, prefix);
        ordinary = new OpenSearchSpanBatchWriter(client, new NoOpWorkRequests(), prefix, meters);
    }

    void write(IngestBatch batch) throws IOException {
        if (!batch.spans().isEmpty()) {
            Instant from = batch.spans().getFirst().receivedAt();
            Instant until = from;
            for (var span : batch.spans()) {
                from = span.receivedAt().isBefore(from) ? span.receivedAt() : from;
                until = span.receivedAt().isAfter(until) ? until : until;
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
        ordinary.write(batch);
        client.indices().refresh(refresh -> refresh.index(prefix + "-*-read-v1"));
    }

    void refreshImportant() throws IOException {
        client.indices().refresh(refresh -> refresh.index(prefix + "-important-*-v1"));
    }

    JsonNode registry(TraceId traceId) throws IOException {
        return client.get(
                        get -> get.index(prefix + "-important-registry-v1")
                                .id(traceId.toHex())
                                .routing(traceId.toHex())
                                .realtime(true),
                        JsonNode.class)
                .source();
    }

    void markDeleting(TraceId traceId, long token) throws IOException {
        client.update(
                update -> update.index(prefix + "-important-registry-v1")
                        .id(traceId.toHex())
                        .routing(traceId.toHex())
                        .doc(Map.of(
                                "state", "DELETING", "deleting_since", NOW.toString(), "deletion_fencing_token", token))
                        .refresh(Refresh.True),
                JsonNode.class);
    }

    void dropOrdinary(TraceId traceId) throws IOException {
        var response = client.deleteByQuery(delete -> delete.index(
                        prefix + "-span-read-v1", prefix + "-attribute-read-v1")
                .query(query -> query.term(term -> term.field("trace_id").value(FieldValue.of(traceId.toHex()))))
                .conflicts(Conflicts.Abort)
                .refresh(Refresh.True));
        if (!response.failures().isEmpty()) {
            throw new IllegalStateException("Cannot delete ordinary fixture");
        }
    }

    long count(String family, TraceId traceId) throws IOException {
        var response = client.search(
                search -> search.index(prefix + "-" + family + "-v1")
                        .size(0)
                        .trackTotalHits(total -> total.enabled(true))
                        .query(query ->
                                query.term(term -> term.field("trace_id").value(FieldValue.of(traceId.toHex())))),
                JsonNode.class);
        return response.hits().total().value();
    }

    void deleteIndex(String family) throws IOException {
        client.indices().delete(delete -> delete.index(prefix + "-" + family + "-v1"));
    }

    void provision() {
        new OpenSearchSchemaProvisioner(client, prefix, CLOCK).provision();
    }

    /** Выполняет тестовый generic request для проверки failure cleanup без изменения production API. */
    Response execute(Requests.JsonBodyBuilder request) throws IOException {
        return client.generic().execute(request.build());
    }

    @Override
    public void close() throws IOException {
        probe.reset(prefix);
        meters.close();
    }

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
