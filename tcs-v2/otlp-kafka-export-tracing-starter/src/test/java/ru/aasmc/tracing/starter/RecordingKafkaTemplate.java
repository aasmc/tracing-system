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
 * {@link KafkaTemplate} поверх {@link MockProducer}: записывает каждую отправленную запись без брокера. Отправки
 * остаются ожидающими до {@link #acknowledgeAll()} или {@link #failNext(RuntimeException)}, поэтому тесты
 * контролируют, когда завершаются экспорты; сбросы и перезапуски продюсера подсчитываются.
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

    /** Записи, отправленные к этому моменту, в порядке отправки. */
    List<ProducerRecord<String, byte[]>> sent() {
        return producer.history();
    }

    void acknowledgeAll() {
        while (producer.completeNext()) {
            // завершить каждую ожидающую отправку
        }
    }

    void failNext(RuntimeException exception) {
        producer.errorNext(exception);
    }

    int flushes() {
        return flushes.get();
    }

    /** Как часто продюсер закрывался через {@code ProducerFactory.reset()}. */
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
