package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch.core.GetResponse;
import org.springframework.test.context.TestPropertySource;
import ru.aasmc.tracing.collector.ingest.partition.OrdinaryIndexMaintainer;
import ru.aasmc.tracing.collector.ingest.write.ResourceWriteCache;
import ru.aasmc.tracing.collector.opensearch.codec.DocumentIds;
import ru.aasmc.tracing.collector.opensearch.schema.IndexNames;
import ru.aasmc.tracing.collector.testmodel.ingest.OtlpRecords;
import ru.aasmc.tracing.testinfra.MutableClock;
import tools.jackson.databind.JsonNode;

/** Split trace: ресурс обязан существовать в каждом bucket со спанами даже после заполнения cache. */
@IngesterIT
@TestPropertySource(
        properties = {
            "tcs.ingest.topic=otlp-traces-os-resource-fanout",
            "spring.kafka.consumer.group-id=tc-ingester-os-resource-fanout",
            "tc.test.jdbc-writer=false"
        })
class OpenSearchResourceFanOutIT {

    private static final String TOPIC = "otlp-traces-os-resource-fanout";
    private static final String TRACE_ID = "aa100000000000000000000000000001";
    private static final String SERVICE = "split-resource-service";

    static {
        MessagingITSupport.createTopic(TOPIC);
    }

    private final IngestService ingestService;
    private final ResourceWriteCache resourceCache;
    private final OrdinaryIndexMaintainer maintainer;
    private final OpenSearchClient client;
    private final MutableClock clock;

    OpenSearchResourceFanOutIT(
            IngestService ingestService,
            ResourceWriteCache resourceCache,
            OrdinaryIndexMaintainer maintainer,
            OpenSearchClient client,
            MutableClock clock) {
        this.ingestService = ingestService;
        this.resourceCache = resourceCache;
        this.maintainer = maintainer;
        this.client = client;
        this.clock = clock;
    }

    @BeforeEach
    void realClock() {
        clock.reset();
    }

    @Test
    @DisplayName("Resource fan-out во все buckets, replay не создаёт дублей и не добавляет лишних документов")
    void given_splitTraceAcrossBuckets_when_ingestedAndReplayed_then_resourceExistsExactlyOncePerBucket()
            throws IOException {
        Instant later = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        Instant earlier = later.minus(Duration.ofMinutes(15));
        ConsumerRecord<String, byte[]> earlyRecord = record(TRACE_ID, "aa10000000000001", earlier);
        ConsumerRecord<String, byte[]> laterRecord = record(TRACE_ID, "aa10000000000002", later);
        maintainer.ensureNow();
        int cacheSizeBefore = resourceCache.size();

        ingestService.ingest(List.of(earlyRecord, laterRecord));

        String earlyResourceHash = spanResourceHash(TRACE_ID, earlier, "aa10000000000001");
        String laterResourceHash = spanResourceHash(TRACE_ID, later, "aa10000000000002");
        assertThat(laterResourceHash).isEqualTo(earlyResourceHash);
        long resourceHash = DocumentIds.resourceHash(earlyResourceHash).value();
        assertThat(resourceCache.size()).isEqualTo(cacheSizeBefore + 2);
        assertThat(resourceDocument(earlier, resourceHash)
                        .source()
                        .get("seen_at")
                        .stringValue())
                .isEqualTo(earlier.toString());
        assertThat(resourceDocument(later, resourceHash).source().get("seen_at").stringValue())
                .isEqualTo(later.toString());
        assertThat(countSpan(earlier)).isEqualTo(1);
        assertThat(countSpan(later)).isEqualTo(1);
        assertThat(countResource(earlier, resourceHash)).isEqualTo(1);
        assertThat(countResource(later, resourceHash)).isEqualTo(1);

        ingestService.ingest(List.of(earlyRecord, laterRecord));
        client.indices().refresh(r -> r.index("tc-resource-v1-*", "tc-span-v1-*"));

        assertThat(resourceCache.size()).isEqualTo(cacheSizeBefore + 2);
        assertThat(countResource(earlier, resourceHash)).isEqualTo(1);
        assertThat(countResource(later, resourceHash)).isEqualTo(1);
        assertThat(countSpan(earlier)).isEqualTo(1);
        assertThat(countSpan(later)).isEqualTo(1);
    }

    @Test
    @DisplayName("Mixed fresh/stale: записываются только новые bucket/resource пары, fresh hash неизменен")
    void given_freshAndNewBucketsWithTwoResources_when_replayed_then_onlyStalePairsAreWritten() throws IOException {
        String traceId = "aa110000000000000000000000000001";
        String serviceA = "mixed-resource-a";
        String serviceB = "mixed-resource-b";
        Instant later = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        Instant earlier = later.minus(Duration.ofMinutes(15));
        ConsumerRecord<String, byte[]> initialA = record(traceId, "aa11000000000001", earlier, serviceA);
        maintainer.ensureNow();
        ingestService.ingest(List.of(initialA));

        long hashA = DocumentIds.resourceHash(spanResourceHash(traceId, earlier, "aa11000000000001"))
                .value();
        JsonNode initialDocument = resourceDocument(earlier, hashA).source();
        String initialSeenAt = initialDocument.get("seen_at").stringValue();
        String initialContentHash = initialDocument.get("content_hash").stringValue();
        assertThat(resourceCache.isStale(hashA, earlier)).isFalse();
        assertThat(resourceCache.isStale(hashA, later)).isTrue();

        ConsumerRecord<String, byte[]> replayA = record(traceId, "aa11000000000002", later, serviceA);
        ConsumerRecord<String, byte[]> earlyB = record(traceId, "aa11000000000003", earlier, serviceB);
        ConsumerRecord<String, byte[]> laterB = record(traceId, "aa11000000000004", later, serviceB);
        ingestService.ingest(List.of(replayA, earlyB, laterB));

        long hashB = DocumentIds.resourceHash(spanResourceHash(traceId, earlier, "aa11000000000003"))
                .value();
        assertThat(resourceDocument(earlier, hashA).source().get("seen_at").stringValue())
                .isEqualTo(initialSeenAt);
        assertThat(resourceDocument(earlier, hashA).source().get("content_hash").stringValue())
                .isEqualTo(initialContentHash);
        assertThat(resourceDocument(later, hashA).source().get("seen_at").stringValue())
                .isEqualTo(later.toString());
        assertThat(resourceDocument(earlier, hashB).source().get("seen_at").stringValue())
                .isEqualTo(earlier.toString());
        assertThat(resourceDocument(later, hashB).source().get("seen_at").stringValue())
                .isEqualTo(later.toString());
        assertThat(resourceCache.isStale(hashA, earlier)).isFalse();
        assertThat(resourceCache.isStale(hashA, later)).isFalse();
        assertThat(resourceCache.isStale(hashB, earlier)).isFalse();
        assertThat(resourceCache.isStale(hashB, later)).isFalse();

        ingestService.ingest(List.of(replayA, earlyB, laterB));
        client.indices().refresh(r -> r.index("tc-resource-v1-*"));

        assertThat(resourceDocument(earlier, hashA).source().get("content_hash").stringValue())
                .isEqualTo(initialContentHash);
        assertThat(countResource(earlier, hashA)).isEqualTo(1);
        assertThat(countResource(later, hashA)).isEqualTo(1);
        assertThat(countResource(earlier, hashB)).isEqualTo(1);
        assertThat(countResource(later, hashB)).isEqualTo(1);
    }

    private String spanResourceHash(String traceId, Instant receivedAt, String spanId) throws IOException {
        String id = traceId + ":" + spanId + ":" + receivedAt.toEpochMilli();
        return client.get(
                        g -> g.index(index("span", receivedAt))
                                .id(id)
                                .routing(traceId)
                                .realtime(true),
                        JsonNode.class)
                .source()
                .get("resource_hash")
                .stringValue();
    }

    private GetResponse<JsonNode> resourceDocument(Instant receivedAt, long resourceHash) throws IOException {
        String routing = DocumentIds.resourceHash(resourceHash);
        return client.get(
                g -> g.index(index("resource", receivedAt))
                        .id(routing)
                        .routing(routing)
                        .realtime(true),
                JsonNode.class);
    }

    private long countResource(Instant receivedAt, long resourceHash) throws IOException {
        String hash = DocumentIds.resourceHash(resourceHash);
        client.indices().refresh(r -> r.index(index("resource", receivedAt)));
        return client.search(
                        s -> s.index(index("resource", receivedAt))
                                .size(0)
                                .trackTotalHits(t -> t.enabled(true))
                                .query(q -> q.term(t -> t.field("resource_hash").value(FieldValue.of(hash)))),
                        Void.class)
                .hits()
                .total()
                .value();
    }

    private long countSpan(Instant receivedAt) throws IOException {
        client.indices().refresh(r -> r.index(index("span", receivedAt)));
        return client.search(
                        s -> s.index(index("span", receivedAt))
                                .size(0)
                                .trackTotalHits(t -> t.enabled(true))
                                .query(q -> q.term(t -> t.field("trace_id").value(FieldValue.of(TRACE_ID)))),
                        Void.class)
                .hits()
                .total()
                .value();
    }

    private static ConsumerRecord<String, byte[]> record(String traceId, String spanId, Instant receivedAt) {
        return record(traceId, spanId, receivedAt, SERVICE);
    }

    private static ConsumerRecord<String, byte[]> record(
            String traceId, String spanId, Instant receivedAt, String serviceName) {
        return OtlpRecords.singleSpan(
                traceId,
                spanId,
                receivedAt.minusSeconds(30),
                receivedAt,
                Map.of("fanout.key", "shared"),
                List.of("fanout.key"),
                serviceName);
    }

    private static String index(String family, Instant receivedAt) {
        return IndexNames.bucket("tc-" + family + "-v1-", receivedAt).name();
    }
}
