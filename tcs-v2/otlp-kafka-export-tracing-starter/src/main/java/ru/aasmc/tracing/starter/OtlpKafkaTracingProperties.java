package ru.aasmc.tracing.starter;

import java.util.ArrayList;
import java.util.List;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;

/**
 * Settings of the starter under {@code tcs.tracing}. {@code kafka} is a complete Spring Boot Kafka configuration of its
 * own, independent of {@code spring.kafka}, so traces can go to another cluster than the application's data. Batching
 * is Spring Boot's: {@code management.opentelemetry.tracing.export.*}.
 */
@ConfigurationProperties("tcs.tracing")
public class OtlpKafkaTracingProperties {

    /**
     * Default for how long a send may wait for broker metadata. Kafka's own default (60 s) would stall the single
     * export thread for a minute per trace while the broker is unreachable; spans queue up meanwhile and are dropped
     * once the queue is full, as with any unreachable trace backend.
     */
    private static final String MAX_BLOCK_DEFAULT_MS = "5000";

    /** Whether spans are exported to Kafka; Spring Boot's own OTLP trace export is off while this is on. */
    private boolean enabled = true;

    /** Topic the trace records are sent to. */
    private String topic = "otlp-traces";

    /** Attribute keys, set by code other than {@code @TraceAttribute}, whose values the trace backend should index. */
    private List<String> searchableAttributeKeys = new ArrayList<>();

    private final KafkaProperties kafka = new KafkaProperties();

    public OtlpKafkaTracingProperties() {
        kafka.getProducer().setAcks("all");
        kafka.getProducer().setRetries(Integer.MAX_VALUE);
        kafka.getProducer().getProperties().put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true");
        kafka.getProducer().getProperties().put(ProducerConfig.MAX_BLOCK_MS_CONFIG, MAX_BLOCK_DEFAULT_MS);
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getTopic() {
        return topic;
    }

    public void setTopic(String topic) {
        this.topic = topic;
    }

    public List<String> getSearchableAttributeKeys() {
        return searchableAttributeKeys;
    }

    public void setSearchableAttributeKeys(List<String> searchableAttributeKeys) {
        this.searchableAttributeKeys = searchableAttributeKeys;
    }

    public KafkaProperties getKafka() {
        return kafka;
    }
}
