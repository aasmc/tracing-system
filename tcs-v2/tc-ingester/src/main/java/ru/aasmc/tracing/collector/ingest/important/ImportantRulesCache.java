package ru.aasmc.tracing.collector.ingest.important;

import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;
import ru.aasmc.tracing.collector.opensearch.settings.ImportantRulesSnapshotStrategy;

/**
 * Создаёт неизменяемый снимок правил на каждый ingest batch. Стратегия читает полный список в одном OpenSearch PIT,
 * поэтому отдельная revision-запись и повторное использование устаревшего снимка больше не нужны. Все страницы одного
 * вызова относятся к одному моменту; mutation после создания PIT применится со следующего batch. Сбой чтения не
 * заменяется пустым или прежним списком, чтобы пакет не был классифицирован по неподтверждённым настройкам.
 */
public class ImportantRulesCache {

    private final ImportantRulesSnapshotStrategy snapshots;

    public ImportantRulesCache(ImportantRulesSnapshotStrategy snapshots) {
        this.snapshots = snapshots;
    }

    /**
     * Загружает полный согласованный список и оставляет только включённые правила. Возвращаемый snapshot используется
     * одним batch/backfill-циклом и не изменяется во время классификации его записей.
     */
    public ImportantRulesSnapshot snapshot() {
        return new ImportantRulesSnapshot(snapshots.loadSnapshot().stream()
                .filter(ImportantTraceRule::enabled)
                .toList());
    }
}
