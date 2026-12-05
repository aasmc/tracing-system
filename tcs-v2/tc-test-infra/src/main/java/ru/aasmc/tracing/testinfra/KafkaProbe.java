package ru.aasmc.tracing.testinfra;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.jspecify.annotations.Nullable;

/**
 * Тестовый клиент Kafka: отправляет сырые байты с заголовками и читает топик с начала. Никогда не создаёт топики;
 * используйте {@link KafkaTopicsFixture}.
 */
public final class KafkaProbe {

    private static final long TIMEOUT_SECONDS = 30;

    private final String bootstrapServers;

    private KafkaProbe(String bootstrapServers) {
        this.bootstrapServers = bootstrapServers;
    }

    public static KafkaProbe tcs() {
        return new KafkaProbe(TcContainers.kafka().getBootstrapServers());
    }

    /** Отправляет запись со строковым ключом (UTF-8) — так её отправил бы продюсер стартера. */
    public RecordMetadata send(String topic, @Nullable String key, byte[] value, List<Header> headers) {
        return send(topic, key == null ? null : key.getBytes(StandardCharsets.UTF_8), value, headers);
    }

    /** Отправляет одну запись и ждёт подтверждения. {@code key} может быть {@code null}. */
    public RecordMetadata send(String topic, byte[] key, byte[] value, List<Header> headers) {
        try (KafkaProducer<byte[], byte[]> producer = producer(Map.of())) {
            return producer.send(new ProducerRecord<>(topic, null, key, value, headers))
                    .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("send to " + topic + " failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /**
     * Отправляет запись с явной меткой времени и ждёт подтверждения — для тестов, которым важно время приёма
     * записи, а не время брокера.
     */
    public RecordMetadata send(
            String topic, @Nullable String key, byte[] value, List<Header> headers, long timestampMillis) {
        return send(topic, key == null ? null : key.getBytes(StandardCharsets.UTF_8), value, headers, timestampMillis);
    }

    /**
     * Отправляет запись с явной меткой времени и ждёт подтверждения — для тестов, которым важно время приёма
     * записи, а не время брокера.
     */
    public RecordMetadata send(String topic, byte[] key, byte[] value, List<Header> headers, long timestampMillis) {
        try (KafkaProducer<byte[], byte[]> producer = producer(Map.of())) {
            return producer.send(new ProducerRecord<>(topic, null, timestampMillis, key, value, headers))
                    .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("send to " + topic + " failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** Продюсер с тестовыми настройками по умолчанию ({@code acks=all}); {@code overrides} побеждают. Закрывает вызывающий. */
    public KafkaProducer<byte[], byte[]> producer(Map<String, Object> overrides) {
        Map<String, Object> props = new HashMap<>();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ProducerConfig.ACKS_CONFIG, "all");
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class);
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class);
        props.putAll(overrides);
        return new KafkaProducer<>(props);
    }

    /**
     * Читает {@code topic} с начала одноразовой группой, пока не прочитает {@code expected} записей или не истечёт
     * {@code timeout}, и возвращает прочитанное. Группа не фиксирует смещения.
     */
    public List<ConsumerRecord<byte[], byte[]>> readFromBeginning(String topic, int expected, Duration timeout) {
        Map<String, Object> props = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG,
                bootstrapServers,
                ConsumerConfig.GROUP_ID_CONFIG,
                "tc-test-probe-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG,
                "earliest",
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG,
                false,
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG,
                ByteArrayDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG,
                ByteArrayDeserializer.class);
        List<ConsumerRecord<byte[], byte[]>> records = new ArrayList<>();
        long deadline = System.nanoTime() + timeout.toNanos();
        try (KafkaConsumer<byte[], byte[]> consumer = new KafkaConsumer<>(props)) {
            consumer.subscribe(List.of(topic));
            while (records.size() < expected && System.nanoTime() < deadline) {
                consumer.poll(Duration.ofMillis(200)).forEach(records::add);
            }
        }
        return records;
    }

    /**
     * Сбрасывает зафиксированные смещения группы на начало топика — как {@code kafka-consumer-groups
     * --reset-offsets --to-earliest}. Группа при этом должна быть неактивна (контейнер слушателя остановлен).
     */
    public void resetToBeginning(String group, String topic) {
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers))) {
            Map<TopicPartition, OffsetSpec> request = new HashMap<>();
            describePartitions(admin, topic).forEach(partition -> request.put(partition, OffsetSpec.earliest()));
            Map<TopicPartition, OffsetAndMetadata> beginning = new HashMap<>();
            admin.listOffsets(request)
                    .all()
                    .get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .forEach((partition, offset) -> beginning.put(partition, new OffsetAndMetadata(offset.offset())));
            admin.alterConsumerGroupOffsets(group, beginning).all().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("resetToBeginning for " + group + " failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** Конечные смещения топика по партициям — чему равен лаг без зафиксированных смещений. */
    public Map<TopicPartition, Long> endOffsets(String topic) {
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers))) {
            Map<TopicPartition, OffsetSpec> request = new HashMap<>();
            describePartitions(admin, topic).forEach(partition -> request.put(partition, OffsetSpec.latest()));
            Map<TopicPartition, Long> end = new HashMap<>();
            admin.listOffsets(request)
                    .all()
                    .get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .forEach((partition, offset) -> end.put(partition, offset.offset()));
            return end;
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("endOffsets for " + topic + " failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static List<TopicPartition> describePartitions(Admin admin, String topic)
            throws ExecutionException, InterruptedException, TimeoutException {
        List<TopicPartition> partitions = new ArrayList<>();
        admin.describeTopics(List.of(topic))
                .allTopicNames()
                .get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .get(topic)
                .partitions()
                .forEach(info -> partitions.add(new TopicPartition(topic, info.partition())));
        return partitions;
    }

    /** Зафиксированные смещения группы потребителей по партициям топика. */
    public Map<TopicPartition, OffsetAndMetadata> committedOffsets(String group, String topic) {
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers))) {
            Map<TopicPartition, OffsetAndMetadata> offsets = admin.listConsumerGroupOffsets(group)
                    .partitionsToOffsetAndMetadata()
                    .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            Map<TopicPartition, OffsetAndMetadata> forTopic = new HashMap<>();
            offsets.forEach((partition, offset) -> {
                if (partition.topic().equals(topic)) {
                    forTopic.put(partition, offset);
                }
            });
            return forTopic;
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("committedOffsets for " + group + " failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
