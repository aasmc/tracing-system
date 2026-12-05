package ru.aasmc.tracing.collector.ingest.important;

import java.util.List;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;

/**
 * Неизменяемый снимок включённых правил важности на одну ревизию настроек. Один пакет опроса обрабатывается
 * целиком одним снимком: правила не меняются посреди пакета, а перезагрузка происходит только при смене
 * {@code runtime_settings_revision}.
 *
 * @param revision ревизия настроек, на которой снят снимок
 * @param rules включённые правила в порядке чтения из базы
 */
public record ImportantRulesSnapshot(long revision, List<ImportantTraceRule> rules) {

    public ImportantRulesSnapshot {
        if (revision < 0) {
            throw new IllegalArgumentException("revision must not be negative");
        }
        rules = List.copyOf(rules);
    }
}
