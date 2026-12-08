package ru.aasmc.tracing.collector.ingest.partition;

import org.springframework.context.SmartLifecycle;

/**
 * Один прогон обслуживания партиций до начала опроса Kafka. Контейнеры слушателей Kafka — {@code SmartLifecycle}
 * с фазой по умолчанию (наибольшей), а этот бин стартует в фазе 0, поэтому его {@link #start()} завершается
 * раньше, чем консьюмер читает первую запись: свежая база получает партиции до первой вставки. {@code
 * ApplicationRunner} не подходит — он выполняется после refresh контекста, когда контейнеры уже опрашивают.
 */
public class StartupPartitionMaintenance implements SmartLifecycle {

    private final OrdinaryIndexMaintainer maintainer;
    private volatile boolean running;

    public StartupPartitionMaintenance(OrdinaryIndexMaintainer maintainer) {
        this.maintainer = maintainer;
    }

    @Override
    public void start() {
        maintainer.runOnce();
        running = true;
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
        return 0;
    }
}
