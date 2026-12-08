package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.Refresh;
import org.opensearch.client.opensearch.core.GetResponse;
import org.springframework.test.context.TestPropertySource;
import ru.aasmc.tracing.collector.ingest.partition.OrdinaryIndexMaintainer;
import ru.aasmc.tracing.collector.opensearch.schema.IndexNames;
import ru.aasmc.tracing.collector.testmodel.ingest.OtlpRecords;
import ru.aasmc.tracing.testinfra.KafkaProbe;
import ru.aasmc.tracing.testinfra.MutableClock;
import tools.jackson.databind.JsonNode;

/** Настоящий Kafka BATCH consumer и production OpenSearch writer, без JDBC ordinary override. */
@IngesterIT
@TestPropertySource(
        properties = {
            "tcs.ingest.topic=otlp-traces-os-failure",
            "spring.kafka.consumer.group-id=tc-ingester-os-failure",
            "tc.test.jdbc-writer=false",
            "tcs.ingest.retry-max-interval=1s"
        })
class OpenSearchWriteFailureIT {

    private static final String TOPIC = "otlp-traces-os-failure";
    private static final String GROUP = "tc-ingester-os-failure";
    private static final String FIRST_TRACE = "aa080000000000000000000000000001";
    private static final String SECOND_TRACE = "aa080000000000000000000000000002";
    private static final String SECOND_SPAN = "aa08000000000002";

    static {
        MessagingITSupport.createTopic(TOPIC);
    }

    private final OpenSearchClient client;
    private final OrdinaryIndexMaintainer maintainer;
    private final MutableClock clock;

    OpenSearchWriteFailureIT(OpenSearchClient client, OrdinaryIndexMaintainer maintainer, MutableClock clock) {
        this.client = client;
        this.maintainer = maintainer;
        this.clock = clock;
    }

    @BeforeEach
    void realClock() {
        clock.reset();
    }

    @Test
    @DisplayName("Conflicting create 409 оставляет Kafka offset на предыдущем record при nonzero end offset")
    void given_conflictingSecondRecord_when_consumerFails_then_secondOffsetIsNotCommitted() throws Exception {
        Instant now = Instant.now();
        maintainer.ensureNow();
        ConsumerRecord<String, byte[]> first = record(FIRST_TRACE, "aa08000000000001", now);
        ConsumerRecord<String, byte[]> second = record(SECOND_TRACE, SECOND_SPAN, now);
        RecordMetadata firstMetadata = MessagingITSupport.produce(TOPIC, first);
        MessagingITSupport.awaitCommittedOffsets(GROUP, TOPIC, List.of(firstMetadata));
        TopicPartition partition = new TopicPartition(TOPIC, firstMetadata.partition());
        long firstCommitted =
                KafkaProbe.tcs().committedOffsets(GROUP, TOPIC).get(partition).offset();
        assertThat(firstCommitted).isEqualTo(firstMetadata.offset() + 1);

        String index = IndexNames.bucket("tc-span-v1-", now).name();
        String id = SECOND_TRACE + ":" + SECOND_SPAN + ":" + now.toEpochMilli();
        client.create(c -> c.index(index)
                .id(id)
                .routing(SECOND_TRACE)
                .document(Map.of(
                        "schema_version",
                        1,
                        "content_hash",
                        "conflicting-content",
                        "trace_id",
                        SECOND_TRACE,
                        "span_id",
                        SECOND_SPAN,
                        "resource_hash",
                        "aa080000000000ff"))
                .refresh(Refresh.True));
        try {
            RecordMetadata secondMetadata = MessagingITSupport.produce(TOPIC, second);
            Awaitility.await()
                    .during(Duration.ofSeconds(5))
                    .atMost(Duration.ofSeconds(15))
                    .untilAsserted(() -> {
                        assertThat(KafkaProbe.tcs()
                                        .committedOffsets(GROUP, TOPIC)
                                        .get(partition)
                                        .offset())
                                .isEqualTo(firstCommitted);
                        assertThat(KafkaProbe.tcs().endOffsets(TOPIC).get(partition))
                                .isEqualTo(secondMetadata.offset() + 1);
                    });
        } finally {
            client.delete(d -> d.index(index).id(id).routing(SECOND_TRACE).refresh(Refresh.True));
        }

        Awaitility.await().atMost(MessagingITSupport.AWAIT).untilAsserted(() -> {
            GetResponse<JsonNode> recovered =
                    client.get(g -> g.index(index).id(id).routing(SECOND_TRACE).realtime(true), JsonNode.class);
            assertThat(recovered.found()).isTrue();
            assertThat(recovered.source().get("content_hash").stringValue()).isNotEqualTo("conflicting-content");
        });
    }

    private static ConsumerRecord<String, byte[]> record(String traceId, String spanId, Instant receivedAt) {
        return OtlpRecords.singleSpan(
                traceId,
                spanId,
                receivedAt.minusSeconds(30),
                receivedAt,
                Map.of("failure.key", "value"),
                List.of("failure.key"));
    }
}
