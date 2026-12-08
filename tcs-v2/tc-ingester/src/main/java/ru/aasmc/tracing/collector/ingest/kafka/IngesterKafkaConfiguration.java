package ru.aasmc.tracing.collector.ingest.kafka;

import java.time.Duration;
import org.springframework.boot.kafka.autoconfigure.ConcurrentKafkaListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.ContainerProperties.AckMode;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;
import ru.aasmc.tracing.collector.ingest.IngestMetrics;
import ru.aasmc.tracing.collector.ingest.IngestService;
import ru.aasmc.tracing.collector.ingest.IngesterProperties;
import ru.aasmc.tracing.collector.ingest.partition.OrdinaryIndexMaintainer;

/**
 * Консьюмер {@code otlp-traces}: пакетный контейнер с {@code AckMode.BATCH} — смещения фиксируются после
 * полного ordinary/work/important возврата слушателя. Свойства консьюмера (группа, десериализаторы,
 * размер пакета, изоляция) связываются из {@code spring.kafka.consumer.*}, а фабрика сначала настраивается
 * Boot-конфигуратором из {@code spring.kafka.listener.*} (параллельность 8 — по числу потребителей на
 * партиции production-топика), и только затем добавляет пакетность, подтверждения и обработчик ошибок.
 *
 * <p>Обработчик ошибок повторяет пакет бесконечно с экспоненциальным back-off от 500 мс до настроенного
 * {@code tcs.ingest.retry-max-interval}: сбои здесь инфраструктурные (база, мёртвая очередь) — отравленные
 * записи в мёртвую очередь уходят внутри {@link IngestService}, до обработчика не доходят.
 */
@Configuration(proxyBeanMethods = false)
public class IngesterKafkaConfiguration {

    public static final String OTLP_CONTAINER_FACTORY = "otlpContainerFactory";

    @Bean
    ConcurrentKafkaListenerContainerFactory<Object, Object> otlpContainerFactory(
            ConcurrentKafkaListenerContainerFactoryConfigurer configurer,
            ConsumerFactory<Object, Object> consumerFactory,
            IngesterProperties properties) {
        ConcurrentKafkaListenerContainerFactory<Object, Object> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        configurer.configure(factory, consumerFactory);
        factory.setBatchListener(true);
        factory.getContainerProperties().setAckMode(AckMode.BATCH);
        factory.setCommonErrorHandler(errorHandler(properties.ingest().retryMaxInterval()));
        return factory;
    }

    @Bean
    OtlpRecordListener otlpRecordListener(
            IngestService ingestService, OrdinaryIndexMaintainer maintainer, IngestMetrics metrics) {
        return new OtlpRecordListener(ingestService, maintainer, metrics);
    }

    private static CommonErrorHandler errorHandler(Duration retryMaxInterval) {
        ExponentialBackOff backOff = new ExponentialBackOff(500, 2);
        backOff.setMaxInterval(retryMaxInterval.toMillis());
        return new DefaultErrorHandler(backOff);
    }
}
