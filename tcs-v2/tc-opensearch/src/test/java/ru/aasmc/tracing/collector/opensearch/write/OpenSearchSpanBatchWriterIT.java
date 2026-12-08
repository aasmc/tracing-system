package ru.aasmc.tracing.collector.opensearch.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder.aBatch;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.util.Timeout;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.opensearch.client.json.jackson3.JacksonJsonpMapper;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch.core.GetResponse;
import org.opensearch.client.transport.OpenSearchTransport;
import org.opensearch.client.transport.httpclient5.ApacheHttpClient5TransportBuilder;
import org.springframework.test.context.ContextConfiguration;
import ru.aasmc.tracing.collector.domain.trace.Span;
import ru.aasmc.tracing.collector.opensearch.codec.DocumentIds;
import ru.aasmc.tracing.collector.opensearch.schema.IndexNames;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchSchemaProvisioner;
import ru.aasmc.tracing.collector.opensearch.write.OpenSearchBulkExecutor.CreateOperation;
import ru.aasmc.tracing.collector.persistence.IngestBatch;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequest;
import ru.aasmc.tracing.collector.persistence.OperationWorkRequestRepository;
import ru.aasmc.tracing.collector.persistence.SpanRow;
import ru.aasmc.tracing.testinfra.OpenSearchProbe;
import ru.aasmc.tracing.testinfra.OpenSearchTestContextInitializer;
import ru.aasmc.tracing.testinfra.TcContainers;
import ru.aasmc.tracing.testinfra.TcIntegrationTest;
import ru.aasmc.tracing.testinfra.it.OpenSearchTestApplication;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@TcIntegrationTest
@ContextConfiguration(classes = OpenSearchTestApplication.class, initializers = OpenSearchTestContextInitializer.class)
class OpenSearchSpanBatchWriterIT {

    private static final String OWNER = "tc-test-os-writer";
    private static final Instant NOW = Instant.parse("2038-01-01T00:05:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private final OpenSearchClient client;
    private final OpenSearchProbe probe;
    private final RecordingWorkRequests workRequests = new RecordingWorkRequests();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    OpenSearchSpanBatchWriterIT(OpenSearchClient client) {
        this.client = client;
        this.probe = new OpenSearchProbe(client);
    }

    @BeforeEach
    void provision() throws IOException {
        probe.reset(OWNER);
        new OpenSearchSchemaProvisioner(client, OWNER, CLOCK).provision();
        workRequests.requests.clear();
    }

    @AfterEach
    void cleanup() throws IOException {
        probe.reset(OWNER);
        registry.close();
    }

    @Test
    @DisplayName("Повтор пакета подтверждает deterministic create по realtime content_hash и не создаёт дублей")
    void given_writtenBatch_when_replayed_then_documentsAreIdempotentAndWorkIsAfterOrdinary() throws IOException {
        IngestBatch batch = batch("one");
        OpenSearchSpanBatchWriter writer = writer(client, 100, 3);

        writer.write(batch);
        writer.write(batch);
        client.indices().refresh(r -> r.index(OWNER + "-*-read-v1"));

        SpanRow span = batch.spans().getFirst();
        String spanIndex = index("span", NOW);
        assertThat(probe.count(spanIndex)).isEqualTo(1);
        assertThat(probe.count(index("attribute", NOW))).isEqualTo(1);
        assertThat(probe.count(index("resource", NOW))).isEqualTo(1);
        assertThat(get(spanIndex, DocumentIds.span(span), DocumentIds.traceId(span.traceId()))
                        .source()
                        .get("name")
                        .stringValue())
                .isEqualTo("operation-one");
        assertThat(workRequests.requests).containsExactly(span.traceId(), span.traceId());
    }

    @Test
    @DisplayName(
            "После успешного resource и сбойного span sub-bulk полный replay завершает все три семейства без дублей")
    void given_partialSubBulkFailure_when_fullBatchReplayed_then_previousSuccessIsDuplicate() throws Exception {
        IngestBatch batch = batch("partial");
        try (FaultProxy proxy = new FaultProxy(2, Fault.STATUS_503, Duration.ofSeconds(5));
                OpenSearchTransport transport = proxy.transport()) {
            OpenSearchSpanBatchWriter writer = writer(new OpenSearchClient(transport), 100, 1);
            assertThatThrownBy(() -> writer.write(batch))
                    .isInstanceOfSatisfying(
                            BulkFailure.class,
                            failure -> assertThat(failure.category()).isEqualTo(BulkFailure.Category.RETRY_EXHAUSTED));

            writer(new OpenSearchClient(transport), 100, 3).write(batch);
        }

        client.indices().refresh(r -> r.index(OWNER + "-*-v1-*"));
        assertThat(probe.count(index("resource", NOW))).isEqualTo(1);
        assertThat(probe.count(index("span", NOW))).isEqualTo(1);
        assertThat(probe.count(index("attribute", NOW))).isEqualTo(1);
        assertThat(workRequests.requests).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {429, 503})
    @DisplayName("Retriable HTTP status повторяется с bounded backoff и затем записывает пакет")
    void given_retriableHttpFailure_when_retried_then_sameBatchSucceeds(int status) throws Exception {
        IngestBatch batch = batch("retry-" + status);
        Fault fault = status == 429 ? Fault.STATUS_429 : Fault.STATUS_503;
        try (FaultProxy proxy = new FaultProxy(1, fault, Duration.ofSeconds(5));
                OpenSearchTransport transport = proxy.transport()) {
            writer(new OpenSearchClient(transport), 100, 3).write(batch);
            assertThat(proxy.bulkRequests.get()).isEqualTo(4);
        }
        assertThat(get(
                                index("span", NOW),
                                DocumentIds.span(batch.spans().getFirst()),
                                DocumentIds.traceId(batch.spans().getFirst().traceId()))
                        .found())
                .isTrue();
        assertThat(registry.get("tcs.opensearch.bulk.retries").counter().count())
                .isEqualTo(1);
    }

    @Test
    @DisplayName("Socket timeout после записи повторяется и распознаётся как duplicate, а не как второй документ")
    void given_timeoutAfterAcknowledge_when_retried_then_realtimeGetProvesReplay() throws Exception {
        IngestBatch batch = batch("timeout");
        try (FaultProxy proxy = new FaultProxy(1, Fault.TIMEOUT, Duration.ofMillis(100));
                OpenSearchTransport transport = proxy.transport()) {
            writer(new OpenSearchClient(transport), 100, 3).write(batch);
            assertThat(proxy.bulkRequests.get()).isEqualTo(3);
        }
        client.indices().refresh(r -> r.index(index("span", NOW)));
        assertThat(probe.count(index("span", NOW))).isEqualTo(1);
    }

    @Test
    @DisplayName("Потеря соединения после acknowledge не приводит к overwrite или пропуску work request")
    void given_lostConnectionAfterAcknowledge_when_retried_then_idempotentSuccess() throws Exception {
        IngestBatch batch = batch("ack-loss");
        try (FaultProxy proxy = new FaultProxy(1, Fault.DROP_AFTER_ACK, Duration.ofSeconds(5));
                OpenSearchTransport transport = proxy.transport()) {
            writer(new OpenSearchClient(transport), 100, 3).write(batch);
            assertThat(proxy.bulkRequests.get()).isEqualTo(4);
        }
        assertThat(workRequests.requests).hasSize(1);
        assertThat(get(
                                index("span", NOW),
                                DocumentIds.span(batch.spans().getFirst()),
                                DocumentIds.traceId(batch.spans().getFirst().traceId()))
                        .found())
                .isTrue();
    }

    @Test
    @DisplayName("Ordinary resource от прежнего владельца принимается без overwrite при новом seen_at")
    void given_existingResourceWithDifferentSeenAt_when_newTraceWritten_then_resourcePreserved() throws IOException {
        IngestBatch original = batch("resource-restart");
        OpenSearchSpanBatchWriter writer = writer(client, 100, 3);
        writer.write(original);
        SpanRow originalSpan = original.spans().getFirst();
        Span laterSpan = aSpan().traceId(DocumentIds.traceId("aa000000000000000000000000000099"))
                .spanId("aa00000000000099")
                .name("after-restart")
                .start(originalSpan.startTime())
                .duration(Duration.ofNanos(originalSpan.durationNanos()))
                .attributes(
                        attributes().put("replay.key", "value-resource-restart").build())
                .build();
        IngestBatch later = aBatch().receivedAt(NOW.plusSeconds(5))
                .searchableKeys("replay.key")
                .span(laterSpan, "writer-resource-restart")
                .build();

        writer.write(later);
        client.indices().refresh(refresh -> refresh.index(OWNER + "-*-v1-*"));

        assertThat(probe.count(index("resource", NOW))).isEqualTo(1);
        assertThat(probe.count(index("span", NOW.plusSeconds(5)))).isEqualTo(2);
        assertThat(get(
                                index("span", NOW.plusSeconds(5)),
                                DocumentIds.span(later.spans().getFirst()),
                                DocumentIds.traceId(later.spans().getFirst().traceId()))
                        .found())
                .isTrue();
        assertThat(get(
                                index("resource", NOW),
                                DocumentIds.resource(original.resources().getFirst()),
                                DocumentIds.resourceHash(
                                        original.resources().getFirst().hash()))
                        .source()
                        .get("seen_at")
                        .stringValue())
                .isEqualTo(NOW.toString());
        assertThat(workRequests.requests).hasSize(2);
    }

    @Test
    @DisplayName("Тот же natural ID с другим содержимым отклоняется как conflict и не публикует work request повторно")
    void given_conflictingNaturalId_when_replayed_then_batchFails() {
        IngestBatch original = batch("conflict");
        OpenSearchSpanBatchWriter writer = writer(client, 100, 3);
        writer.write(original);
        SpanRow row = original.spans().getFirst();
        Span changedSpan = aSpan().traceId(DocumentIds.traceId(DocumentIds.traceId(row.traceId())))
                .spanId(DocumentIds.spanId(row.spanId()))
                .name("changed-payload")
                .start(row.startTime())
                .duration(Duration.ofNanos(row.durationNanos()))
                .attributes(attributes().put("replay.key", "different").build())
                .build();
        IngestBatch changed = aBatch().receivedAt(NOW)
                .searchableKeys("replay.key")
                .span(changedSpan, "writer-conflict")
                .build();

        assertThatThrownBy(() -> writer.write(changed))
                .isInstanceOfSatisfying(
                        BulkFailure.class,
                        failure -> assertThat(failure.category()).isEqualTo(BulkFailure.Category.CONFLICT));
        assertThat(workRequests.requests).hasSize(1);
    }

    @Test
    @DisplayName("Strict mapping 400 является non-retriable content ошибкой реального OpenSearch")
    void given_unknownStrictField_when_bulkExecuted_then_mappingFailureIsNotRetried() {
        String index = index("span", NOW);
        var document = JsonMapper.builder().build().createObjectNode();
        document.put("schema_version", 1);
        document.put("content_hash", "hash");
        document.put("trace_id", "aa000000000000000000000000000001");
        document.put("span_id", "aa00000000000001");
        document.put("resource_hash", "aa00000000000002");
        document.put("unexpected_field", "rejected");
        OpenSearchBulkExecutor executor = executor(client, 100, 3);

        assertThatThrownBy(() -> executor.execute(List.of(new CreateOperation(
                        index, "mapping-test", document.get("trace_id").stringValue(), document))))
                .isInstanceOfSatisfying(BulkFailure.class, failure -> {
                    assertThat(failure.category()).isEqualTo(BulkFailure.Category.NON_RETRIABLE);
                    assertThat(failure.retriable()).isFalse();
                });
    }

    @Test
    @DisplayName("Missing concrete bucket классифицируется как expired и не пересоздаётся writer")
    void given_deletedBucket_when_write_then_expiredFailureDoesNotRecreateIndex() throws IOException {
        IngestBatch batch = batch("expired");
        client.indices().delete(d -> d.index(index("resource", NOW)));

        assertThatThrownBy(() -> writer(client, 100, 3).write(batch))
                .isInstanceOfSatisfying(
                        BulkFailure.class,
                        failure -> assertThat(failure.category()).isEqualTo(BulkFailure.Category.EXPIRED_BUCKET));
        assertThat(probe.indexExists(index("resource", NOW))).isFalse();
        assertThat(workRequests.requests).isEmpty();
    }

    private OpenSearchSpanBatchWriter writer(OpenSearchClient writerClient, int maxActions, int maxAttempts) {
        return new OpenSearchSpanBatchWriter(executor(writerClient, maxActions, maxAttempts), workRequests, OWNER);
    }

    private OpenSearchBulkExecutor executor(OpenSearchClient executorClient, int maxActions, int maxAttempts) {
        return new OpenSearchBulkExecutor(
                executorClient,
                registry,
                maxActions,
                64 * 1024,
                maxAttempts,
                Duration.ofMillis(1),
                Duration.ofMillis(5));
    }

    private static IngestBatch batch(String suffix) {
        Span span = aSpan().name("operation-" + suffix)
                .start(NOW.minusSeconds(30))
                .attributes(attributes().put("replay.key", "value-" + suffix).build())
                .build();
        return aBatch().receivedAt(NOW)
                .searchableKeys("replay.key")
                .span(span, "writer-" + suffix)
                .build();
    }

    private GetResponse<JsonNode> get(String index, String id, String routing) throws IOException {
        return client.get(g -> g.index(index).id(id).routing(routing).realtime(true), JsonNode.class);
    }

    private static String index(String family, Instant receivedAt) {
        return IndexNames.bucket(OWNER + "-" + family + "-v1-", receivedAt).name();
    }

    private enum Fault {
        STATUS_429,
        STATUS_503,
        TIMEOUT,
        DROP_AFTER_ACK
    }

    /** Последовательно фиксирует вызовы work port без подмены ordinary OpenSearch документов. */
    private static final class RecordingWorkRequests implements OperationWorkRequestRepository {
        private final List<UUID> requests = new CopyOnWriteArrayList<>();

        @Override
        public void request(Collection<UUID> traceIds, Instant now) {
            requests.addAll(traceIds);
        }

        @Override
        public List<OperationWorkRequest> nextPending(int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void markProcessed(OperationWorkRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void requeueLiveTraces(Instant now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void deleteCompletedBefore(Instant cutoff) {
            throw new UnsupportedOperationException();
        }
    }

    /**
     * Маленький HTTP proxy fault injection: выбранный Bulk либо отклоняется, либо сначала реально выполняется на
     * singleton OpenSearch и только затем ответ задерживается/обрывается. Все остальные запросы, включая duplicate
     * realtime GET, проходят без подмены ответа.
     */
    private static final class FaultProxy implements AutoCloseable {
        private final int faultAt;
        private final Fault fault;
        private final Duration responseTimeout;
        private final AtomicInteger bulkRequests = new AtomicInteger();
        private final HttpClient forwarder = HttpClient.newHttpClient();
        private final HttpServer server;

        private FaultProxy(int faultAt, Fault fault, Duration responseTimeout) throws IOException {
            this.faultAt = faultAt;
            this.fault = fault;
            this.responseTimeout = responseTimeout;
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", this::handle);
            server.start();
        }

        private OpenSearchTransport transport() {
            return ApacheHttpClient5TransportBuilder.builder(HttpHost.create(uri()))
                    .setMapper(new JacksonJsonpMapper(JsonMapper.builder().build()))
                    .setRequestConfigCallback(request -> request.setResponseTimeout(Timeout.of(responseTimeout)))
                    .build();
        }

        private URI uri() {
            return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        }

        private void handle(HttpExchange exchange) throws IOException {
            byte[] body = exchange.getRequestBody().readAllBytes();
            boolean bulk = exchange.getRequestURI().getPath().equals("/_bulk");
            int requestNumber = bulk ? bulkRequests.incrementAndGet() : -1;
            if (bulk && requestNumber == faultAt && (fault == Fault.STATUS_429 || fault == Fault.STATUS_503)) {
                int status = fault == Fault.STATUS_429 ? 429 : 503;
                respond(
                        exchange,
                        status,
                        ("{\"error\":{\"type\":\"injected_retry\"},\"status\":" + status + "}")
                                .getBytes(StandardCharsets.UTF_8));
                return;
            }
            HttpRequest request = HttpRequest.newBuilder(target(exchange.getRequestURI()))
                    .method(exchange.getRequestMethod(), HttpRequest.BodyPublishers.ofByteArray(body))
                    .header("Content-Type", "application/x-ndjson")
                    .build();
            HttpResponse<byte[]> response;
            try {
                response = forwarder.send(request, HttpResponse.BodyHandlers.ofByteArray());
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                exchange.close();
                return;
            }
            if (bulk && requestNumber == faultAt && fault == Fault.DROP_AFTER_ACK) {
                exchange.close();
                return;
            }
            if (bulk && requestNumber == faultAt && fault == Fault.TIMEOUT) {
                try {
                    Thread.sleep(responseTimeout.multipliedBy(4));
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    exchange.close();
                    return;
                }
            }
            respond(exchange, response.statusCode(), response.body());
        }

        private URI target(URI requestUri) {
            String target = TcContainers.openSearch().getHttpHostAddress();
            return URI.create(target + requestUri);
        }

        private static void respond(HttpExchange exchange, int status, byte[] body) throws IOException {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
