package ru.aasmc.tracing.starter;

import java.util.ArrayList;
import java.util.List;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;

/**
 * Настройки стартера в {@code tcs.tracing}. {@code kafka} — это полная собственная конфигурация Kafka Spring Boot,
 * независимая от {@code spring.kafka}, поэтому трейсы могут идти в другой кластер, нежели данные приложения.
 * Пакетирование — настройка Spring Boot: {@code management.opentelemetry.tracing.export.*}.
 */
@ConfigurationProperties("tcs.tracing")
public class OtlpKafkaTracingProperties {

    /**
     * Значение по умолчанию для ожидания метаданных брокера при отправке. Собственное умолчание Kafka (60 с)
     * блокировало бы единственный поток экспорта на минуту на каждый трейс, пока брокер недоступен; тем временем
     * спаны копятся в очереди и отбрасываются, когда очередь заполнена, как и с любым недоступным бэкендом трейсов.
     */
    private static final String MAX_BLOCK_DEFAULT_MS = "5000";

    /** Экспортируются ли спаны в Kafka; пока это включено, собственный OTLP-экспорт трейсов Spring Boot выключен. */
    private boolean enabled = true;

    /** Топик, в который отправляются записи трейсов. */
    private String topic = "otlp-traces";

    /** Ключи атрибутов, установленных кодом вне {@code @TraceAttribute}, значения которых должен индексировать бэкенд трейсов. */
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
