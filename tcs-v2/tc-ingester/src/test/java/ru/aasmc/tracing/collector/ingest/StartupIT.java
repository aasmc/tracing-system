package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.apache.hc.core5.http.HttpHost;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.json.jackson3.JacksonJsonpMapper;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.transport.httpclient5.ApacheHttpClient5TransportBuilder;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.listener.AbstractMessageListenerContainer;
import org.springframework.test.context.TestPropertySource;
import ru.aasmc.tracing.collector.domain.retention.RetentionWindow;
import ru.aasmc.tracing.collector.ingest.partition.PartitionMaintainer;
import ru.aasmc.tracing.collector.ingest.partition.StartupOrderObserver;
import ru.aasmc.tracing.collector.ingest.partition.StartupPartitionMaintenance;
import ru.aasmc.tracing.collector.opensearch.schema.IndexNames;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.collector.testmodel.ingest.OtlpRecords;
import ru.aasmc.tracing.testinfra.OpenSearchProbe;
import ru.aasmc.tracing.testinfra.TcContainers;

/**
 * Старт на «свежей» схеме: текущие buckets удалены, а запись уже лежит в топике до начала опроса. Стартовый
 * прогон обслуживания (фаза жизненного цикла ниже контейнеров Kafka) создаёт buckets до первой вставки, и
 * запись записывается. Порядок «обслуживание → опрос» доказывает {@link StartupOrderObserver}: он стартует
 * между фазой обслуживания и фазой контейнеров и фиксирует покрытие до начала опроса, поэтому тест не может
 * быть удовлетворён одним лишь восстановлением после {@code BulkFailure} — оно случается позже, на потоке слушателя.
 */
@IngesterIT
@TestPropertySource(properties = {"tcs.ingest.topic=otlp-traces-m06", "spring.kafka.consumer.group-id=tc-ingester-m06"})
class StartupIT {

    private static final String TOPIC = "otlp-traces-m06";
    private static final String GROUP = "tc-ingester-m06";
    private static final String TRACE_ID = "aa060000000000000000000000000001";
    private static final Instant PRODUCED_AT = Instant.now();
    private static final org.apache.kafka.clients.producer.RecordMetadata PRODUCED;

    static {
        MessagingITSupport.createTopic(TOPIC);
        // запись доступна до старта контекста: статический блок выполняется раньше создания контекста
        ConsumerRecord<String, byte[]> record = OtlpRecords.singleSpan(
                TRACE_ID, "aa06000000000001", PRODUCED_AT.minusSeconds(30), PRODUCED_AT, Map.of(), List.of());
        PRODUCED = MessagingITSupport.produce(TOPIC, record);
        // «свежая схема»: текущие concrete buckets удалены до создания контекста
        try (var transport = ApacheHttpClient5TransportBuilder.builder(
                        HttpHost.create(URI.create(TcContainers.openSearch().getHttpHostAddress())))
                .setMapper(new JacksonJsonpMapper())
                .build()) {
            OpenSearchClient client = new OpenSearchClient(transport);
            for (String family : List.of("span", "attribute", "resource")) {
                String index =
                        IndexNames.bucket("tc-" + family + "-v1-", PRODUCED_AT).name();
                client.indices().delete(delete -> delete.index(index).ignoreUnavailable(true));
            }
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private final StartupOrderObserver startupOrder;
    private final OpenSearchProbe openSearch;

    StartupIT(StartupOrderObserver startupOrder, OpenSearchClient client) {
        this.startupOrder = startupOrder;
        this.openSearch = new OpenSearchProbe(client);
    }

    @Test
    @DisplayName("запись, лежавшая в топике до опроса, записывается, а bucket создан стартовым прогоном")
    void given_recordBeforePollingAndNoPartitions_when_contextStarts_then_partitionsThenRow() throws Exception {
        MessagingITSupport.awaitSpanRow(TRACE_ID);
        MessagingITSupport.awaitCommittedOffsets(GROUP, TOPIC, List.of(PRODUCED));

        assertThat(MessagingITSupport.spanCount(DomainIds.traceId(TRACE_ID).toUuid()))
                .isEqualTo(1);
        assertThat(openSearch.indexExists(
                        IndexNames.bucket("tc-span-v1-", PRODUCED_AT).name()))
                .isTrue();
    }

    @Test
    @DisplayName("стартовое обслуживание завершается до начала опроса: bucket coverage есть до старта контейнеров")
    void given_contextStarted_when_startupOrderObserved_then_maintenanceBeforePolling() {
        // наблюдатель зафиксировал состояние между фазой обслуживания и фазой контейнеров Kafka
        assertThat(startupOrder.maintenanceCompleted())
                .as("стартовый прогон обслуживания завершился до фазы наблюдателя")
                .isTrue();
        assertThat(startupOrder.coveredUntil())
                .as("buckets созданы до начала опроса, а не восстановлением после BulkFailure")
                .isNotNull()
                .isAfter(PRODUCED_AT);
        assertThat(startupOrder.anyListenerRunning())
                .as("на момент наблюдения контейнеры слушателя ещё не стартовали")
                .isFalse();
    }

    @Test
    @DisplayName("падение стартового обслуживания обрывает контекст: слушатель фазы Kafka-контейнеров не стартует")
    void given_startupMaintenanceFails_when_contextStarts_then_listenerNeverStarts() {
        ListenerPhaseStandIn standIn = new ListenerPhaseStandIn();
        // дочерний контекст: источник — простой вложенный класс без стереотипов (lite-режим @Bean), поэтому
        // тестовый контекст StartupIT его не подхватывает; стенд-ин регистрируется готовым экземпляром
        SpringApplicationBuilder builder = new SpringApplicationBuilder(FailingStartupConfiguration.class)
                .properties("spring.main.web-application-type=none", "spring.main.banner-mode=off")
                .registerShutdownHook(false)
                .initializers(context -> context.getBeanFactory().registerSingleton("listenerPhaseStandIn", standIn));

        assertThatThrownBy(builder::run)
                .rootCause()
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("database is down");
        assertThat(standIn.started)
                .as("бин фазы Kafka-контейнеров не стартовал после падения стартового обслуживания")
                .isFalse();
    }

    /** Наблюдатель порядка старта живёт только в этом контексте. */
    @TestConfiguration(proxyBeanMethods = false)
    static class StartupOrderObserverConfiguration {

        @Bean
        StartupOrderObserver startupOrderObserver() {
            return new StartupOrderObserver();
        }
    }

    /** Источник дочернего контекста: реальное {@link StartupPartitionMaintenance} с падающим обслуживанием. */
    static class FailingStartupConfiguration {

        @Bean
        StartupPartitionMaintenance startupPartitionMaintenance() {
            return new StartupPartitionMaintenance(new FailingPartitionMaintainer());
        }
    }

    /** Двойник обслуживания, падающий как при недоступной базе; аргументы конструктора не используются. */
    static class FailingPartitionMaintainer extends PartitionMaintainer {

        FailingPartitionMaintainer() {
            super(
                    null,
                    new RetentionWindow(
                            Duration.ofHours(1),
                            Duration.ofMinutes(10),
                            Duration.ofMinutes(30),
                            Duration.ofMinutes(1),
                            Duration.ofMinutes(5)),
                    Duration.ofSeconds(2),
                    Duration.ofMinutes(10),
                    Clock.systemUTC(),
                    null,
                    new SimpleMeterRegistry());
        }

        @Override
        public boolean runOnce() {
            throw new IllegalStateException("database is down");
        }
    }

    /** Стенд-ин слушателя на фазе реальных Kafka-контейнеров ({@link AbstractMessageListenerContainer#DEFAULT_PHASE}). */
    static class ListenerPhaseStandIn implements SmartLifecycle {

        private volatile boolean started;

        @Override
        public void start() {
            started = true;
        }

        @Override
        public void stop() {
            started = false;
        }

        @Override
        public boolean isRunning() {
            return started;
        }

        @Override
        public int getPhase() {
            return AbstractMessageListenerContainer.DEFAULT_PHASE;
        }
    }
}
