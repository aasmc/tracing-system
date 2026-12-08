package ru.aasmc.tracing.collector.ingest.partition;

import org.springframework.scheduling.annotation.Scheduled;

/**
 * Периодический запуск обслуживания партиций. Первая постановка — через интервал после старта: прогон при
 * старте делает {@link StartupPartitionMaintenance} до начала опроса Kafka, и двойной немедленный запуск не
 * нужен. Сбой цикла (например, таймаут блокировки удаления) логируется планировщиком, следующий запуск
 * повторяет работу.
 */
public class PartitionMaintenanceScheduler {

    private final OrdinaryIndexMaintainer maintainer;

    public PartitionMaintenanceScheduler(OrdinaryIndexMaintainer maintainer) {
        this.maintainer = maintainer;
    }

    @Scheduled(
            fixedDelayString = "${tcs.retention.maintenance-interval}",
            initialDelayString = "${tcs.retention.maintenance-interval}")
    public void maintain() {
        maintainer.runOnce();
    }
}
