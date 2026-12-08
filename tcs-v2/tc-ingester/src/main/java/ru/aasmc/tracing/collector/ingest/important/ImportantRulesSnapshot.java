package ru.aasmc.tracing.collector.ingest.important;

import java.util.List;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;

/**
 * Неизменяемый полный OpenSearch snapshot включённых правил одного ingest batch. Согласованность обеспечивается PIT
 * стратегии загрузки, а не отдельной ревизией; доменная версия каждого правила остаётся внутри самого правила.
 *
 * @param rules включённые правила в порядке name,id с исходным порядком критериев
 */
public record ImportantRulesSnapshot(List<ImportantTraceRule> rules) {

    public ImportantRulesSnapshot {
        rules = List.copyOf(rules);
    }
}
