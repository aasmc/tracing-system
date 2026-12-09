package ru.aasmc.tracing.collector.ingest;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import ru.aasmc.tracing.collector.testmodel.ingest.RecordingDeadLetterPublisher;

/**
 * OpenSearch-only fixture ingester'а. Production конфигурация поставляет все repositories; здесь заменяется только
 * исходящая DLQ записывающим двойником. JDBC DataSource, роли и transaction fixtures больше не создаются.
 */
@TestConfiguration(proxyBeanMethods = false)
class IngesterTestConfiguration {

    /** Записывающая замена DLQ; реальную Kafka-публикацию тесты включают через {@code tc.test.recording-dlq=false}. */
    @Bean
    @Primary
    @ConditionalOnProperty(name = "tc.test.recording-dlq", havingValue = "true", matchIfMissing = true)
    RecordingDeadLetterPublisher deadLetterPublisher() {
        return new RecordingDeadLetterPublisher();
    }
}
