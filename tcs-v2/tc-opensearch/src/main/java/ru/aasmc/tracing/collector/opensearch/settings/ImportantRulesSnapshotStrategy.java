package ru.aasmc.tracing.collector.opensearch.settings;

import java.util.List;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;

/**
 * Поставляет полный согласованный снимок правил для одного ingest batch. Реализация обязана читать все страницы
 * одного OpenSearch PIT: отдельная revision-запись не используется и не может скрыть конкурентную mutation.
 */
@FunctionalInterface
public interface ImportantRulesSnapshotStrategy {

    /**
     * Читает правила в стабильном порядке со всеми критериями.
     *
     * @return неизменяемый полный список на момент создания PIT
     */
    List<ImportantTraceRule> loadSnapshot();
}
