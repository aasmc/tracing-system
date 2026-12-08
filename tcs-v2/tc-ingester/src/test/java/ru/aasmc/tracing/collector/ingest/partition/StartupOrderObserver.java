package ru.aasmc.tracing.collector.ingest.partition;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.springframework.beans.BeansException;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.SmartLifecycle;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchIndexRepository;

/**
 * Тестовый наблюдатель порядка старта: стартует в фазе 1 — после {@link StartupPartitionMaintenance} (фаза 0),
 * но до контейнеров слушателей Kafka (фаза {@code Integer.MAX_VALUE - 100}) — и фиксирует, что обслуживание
 * уже завершилось, buckets уже созданы, а опрос ещё не начался. Восстановление после {@code BulkFailure} этот
 * порядок подделать не может: оно случается на потоке слушателя строго после старта контейнеров.
 *
 * <p>Бины запрашиваются у контекста в момент {@link #start()}, а не внедряются в конструктор: объявленная
 * зависимость от реестра слушателей подняла бы его раньше — {@code DefaultLifecycleProcessor} стартует
 * зависимости бина до него самого независимо от фаз, и наблюдение стало бы самосбывающимся.
 */
public class StartupOrderObserver implements SmartLifecycle, ApplicationContextAware {

    private @Nullable ApplicationContext applicationContext;
    private volatile boolean running;
    private volatile boolean maintenanceCompleted;
    private volatile @Nullable Instant coveredUntil;
    private volatile boolean anyListenerRunning;

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        this.applicationContext = applicationContext;
    }

    @Override
    public void start() {
        ApplicationContext context = this.applicationContext;
        if (context == null) {
            throw new IllegalStateException("application context is not set");
        }
        StartupPartitionMaintenance maintenance =
                context.getBeanProvider(StartupPartitionMaintenance.class).getIfAvailable();
        this.maintenanceCompleted = maintenance != null && maintenance.isRunning();
        this.coveredUntil = new OpenSearchIndexRepository(context.getBean(OpenSearchClient.class), "tc")
                .coveredUntil(List.of("span"))
                .orElse(null);
        this.anyListenerRunning = context.getBean(KafkaListenerEndpointRegistry.class).getListenerContainers().stream()
                .anyMatch(MessageListenerContainer::isRunning);
        this.running = true;
    }

    @Override
    public void stop() {
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return 1;
    }

    /** Стартовый прогон обслуживания завершился до этой фазы. */
    public boolean maintenanceCompleted() {
        return maintenanceCompleted;
    }

    /** Покрытие buckets на момент до старта контейнеров; {@code null}, если buckets нет. */
    public @Nullable Instant coveredUntil() {
        return coveredUntil;
    }

    /** Хотя бы один контейнер слушателя уже работал на момент наблюдения. */
    public boolean anyListenerRunning() {
        return anyListenerRunning;
    }
}
