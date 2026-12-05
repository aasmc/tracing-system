package ru.aasmc.tracing.testinfra;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.errors.TopicExistsException;

/**
 * Создаёт топики через {@link Admin}, в точности так, как это делают администраторы платформы. Сам TCS никогда не
 * создаёт топики.
 */
public final class KafkaTopicsFixture {

    public static final String OTLP_TRACES = "otlp-traces";
    public static final String OTLP_TRACES_DLQ = "otlp-traces.dlq";

    /** Меньше партиций, чем в продакшне (24), чтобы тесты были быстрее; маршрутизация key = traceId та же. */
    public static final int TEST_PARTITIONS = 3;

    private static final long TIMEOUT_SECONDS = 30;

    private final String bootstrapServers;

    private KafkaTopicsFixture(String bootstrapServers) {
        this.bootstrapServers = bootstrapServers;
    }

    /** Кластер TCS. */
    public static KafkaTopicsFixture tcs() {
        return new KafkaTopicsFixture(TcContainers.kafka().getBootstrapServers());
    }

    /** Фикстура для брокера с известным адресом — используется при старте контейнера, до singleton. */
    public static KafkaTopicsFixture forBootstrapServers(String bootstrapServers) {
        return new KafkaTopicsFixture(bootstrapServers);
    }

    /** {@code otlp-traces} и {@code otlp-traces.dlq}; уже существующие топики сохраняются. */
    public KafkaTopicsFixture createStandardTopics() {
        return createTopics(List.of(
                new NewTopic(OTLP_TRACES, TEST_PARTITIONS, (short) 1),
                new NewTopic(OTLP_TRACES_DLQ, TEST_PARTITIONS, (short) 1)));
    }

    public KafkaTopicsFixture createTopic(String name, int partitions) {
        return createTopics(List.of(new NewTopic(name, Optional.of(partitions), Optional.empty())));
    }

    public Set<String> listTopics() {
        try (Admin admin = admin()) {
            return admin.listTopics().names().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("listTopics failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private KafkaTopicsFixture createTopics(Collection<NewTopic> topics) {
        try (Admin admin = admin()) {
            for (Map.Entry<String, KafkaFuture<Void>> entry :
                    admin.createTopics(topics).values().entrySet()) {
                try {
                    entry.getValue().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                } catch (ExecutionException e) {
                    if (!(e.getCause() instanceof TopicExistsException)) {
                        throw new IllegalStateException("Cannot create topic " + entry.getKey(), e);
                    }
                }
            }
        } catch (TimeoutException e) {
            throw new IllegalStateException("createTopics timed out", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        return this;
    }

    private Admin admin() {
        return Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers));
    }
}
