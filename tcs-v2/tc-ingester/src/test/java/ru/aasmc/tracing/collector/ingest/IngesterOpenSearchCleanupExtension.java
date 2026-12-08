package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import ru.aasmc.tracing.collector.ingest.write.ResourceWriteCache;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchIndexRepository;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchSchemaProvisioner;
import ru.aasmc.tracing.testinfra.KafkaProbe;

/** Изолирует important fixtures и не даёт Kafka batch предыдущего теста продолжиться после следующей очистки. */
final class IngesterOpenSearchCleanupExtension implements BeforeEachCallback, AfterEachCallback {

    private static final List<String> PERMANENT_INDICES = List.of(
            "tc-important-span-v1",
            "tc-important-attribute-v1",
            "tc-important-resource-v1",
            "tc-important-registry-v1",
            "tc-settings-v1",
            "tc-operation-v1",
            "tc-operation-work-v1",
            "tc-operation-checkpoint-v1",
            "tc-lease-v1");

    @Override
    public void beforeEach(ExtensionContext context) {
        var applicationContext = SpringExtension.getApplicationContext(context);
        applicationContext.getBean(ResourceWriteCache.class).clear();
        OpenSearchClient client = applicationContext.getBean(OpenSearchClient.class);
        OpenSearchIndexRepository indices = new OpenSearchIndexRepository(client, "tc");
        for (String family : List.of("span", "attribute", "resource")) {
            indices.ordinaryBuckets(family).forEach(indices::deleteBucket);
            indices.reconcileReadAlias(family, Set.of());
        }
        try {
            client.indices().delete(delete -> delete.index(PERMANENT_INDICES).ignoreUnavailable(true));
        } catch (IOException exception) {
            throw new UncheckedIOException("OpenSearch ingester fixture cleanup failed", exception);
        }
        new OpenSearchSchemaProvisioner(client, "tc", applicationContext.getBean(Clock.class)).provision();
    }

    @Override
    public void afterEach(ExtensionContext context) {
        if (context.getExecutionException().isPresent()) {
            return;
        }
        var environment = SpringExtension.getApplicationContext(context).getEnvironment();
        String topic = environment.getProperty("tcs.ingest.topic", "otlp-traces");
        String group = environment.getProperty("spring.kafka.consumer.group-id", "tc-ingester");
        Map<TopicPartition, Long> end = KafkaProbe.tcs().endOffsets(topic);
        Awaitility.await().atMost(MessagingITSupport.AWAIT).untilAsserted(() -> {
            Map<TopicPartition, OffsetAndMetadata> committed = KafkaProbe.tcs().committedOffsets(group, topic);
            end.forEach((partition, endOffset) -> {
                if (endOffset == 0) {
                    return;
                }
                OffsetAndMetadata offset = committed.get(partition);
                assertThat(offset)
                        .as("committed offset of partition %s", partition)
                        .isNotNull();
                assertThat(offset.offset()).isGreaterThanOrEqualTo(endOffset);
            });
        });
    }
}
