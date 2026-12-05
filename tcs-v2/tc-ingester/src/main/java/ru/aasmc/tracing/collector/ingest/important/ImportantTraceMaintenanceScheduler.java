package ru.aasmc.tracing.collector.ingest.important;

import org.springframework.scheduling.annotation.Scheduled;

/**
 * Периодический запуск обслуживания важных трейсов с тем же интервалом, что и обслуживание партиций.
 * Первый запуск — через интервал после старта, чтобы не конкурировать со стартовым прогоном партиций;
 * backfill и очистка идемпотентны, поэтому пропущенный тик ничего не теряет.
 */
public class ImportantTraceMaintenanceScheduler {

    private final ImportantTraceMaintenance maintenance;

    public ImportantTraceMaintenanceScheduler(ImportantTraceMaintenance maintenance) {
        this.maintenance = maintenance;
    }

    @Scheduled(
            fixedDelayString = "${tcs.retention.maintenance-interval}",
            initialDelayString = "${tcs.retention.maintenance-interval}")
    public void maintain() {
        maintenance.runOnce();
    }
}
