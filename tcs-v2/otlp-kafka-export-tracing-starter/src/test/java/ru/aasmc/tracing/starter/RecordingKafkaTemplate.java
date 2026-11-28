package ru.aasmc.tracing.starter;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.mock.MockProducerFactory;

/**
 * A {@link KafkaTemplate} over a {@link MockProducer}: records every sent record without a broker. Sends stay pending
 * until {@link #acknowledgeAll()} or {@link #failNext(RuntimeException)}, so tests control when exports complete;
 * flushes and producer resets are counted.
 */
final class RecordingKafkaTemplate extends KafkaTemplate<String, byte[]> {

    private final MockProducer<String, byte[]> producer;
    private final ResetCountingProducerFactory producerFactory;
    private final AtomicInteger flushes = new AtomicInteger();

    private RecordingKafkaTemplate(MockProducer<String, byte[]> producer, ResetCountingProducerFactory factory) {
        super(factory);
        this.producer = producer;
        this.producerFactory = factory;
    }

    static RecordingKafkaTemplate create() {
        MockProducer<String, byte[]> producer =
                new MockProducer<>(false, null, new StringSerializer(), new ByteArraySerializer());
        return new RecordingKafkaTemplate(producer, new ResetCountingProducerFactory(producer));
    }

    /** The records sent so far, in send order. */
    List<ProducerRecord<String, byte[]>> sent() {
        return producer.history();
    }

    void acknowledgeAll() {
        while (producer.completeNext()) {
            // complete every pending send
        }
    }

    void failNext(RuntimeException exception) {
        producer.errorNext(exception);
    }

    int flushes() {
        return flushes.get();
    }

    /** How often the producer was closed through {@code ProducerFactory.reset()}. */
    int producerResets() {
        return producerFactory.resets.get();
    }

    @Override
    public void flush() {
        flushes.incrementAndGet();
        super.flush();
    }

    private static final class ResetCountingProducerFactory extends MockProducerFactory<String, byte[]> {

        private final AtomicInteger resets = new AtomicInteger();

        ResetCountingProducerFactory(MockProducer<String, byte[]> producer) {
            super(() -> producer);
        }

        @Override
        public void reset() {
            resets.incrementAndGet();
        }
    }
}
