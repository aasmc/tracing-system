package ru.aasmc.tracing.collector.ingest.important;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import ru.aasmc.tracing.collector.domain.important.ImportantTraceRule;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.persistence.AttributeRow;

/**
 * Классификатор важных трейсов над строками индекса атрибутов — то есть над ровно теми каноническими
 * значениями, которые реально попали в поисковый индекс. Внутри правила критерии объединяются через
 * {@code AND} (каждая пара ключ/значение встречается хотя бы в одном спане трейса), разные правила — через
 * {@code OR}. Совпадение одного значения в любом спане делает важным весь трейс.
 */
public final class ImportantTraceClassifier {

    /**
     * Раскладывает трейсы пакета по совпавшим правилам.
     *
     * @param attributes строки индекса атрибутов пакета
     * @param enabledRules включённые правила текущего снимка
     * @return по каждому совпавшему трейсу список совпавших правил в порядке снимка; пусто, если совпадений нет
     */
    public Map<UUID, List<ImportantTraceRule>> classify(
            List<AttributeRow> attributes, List<ImportantTraceRule> enabledRules) {
        if (attributes.isEmpty() || enabledRules.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Set<KeyValue>> pairsByTrace = new LinkedHashMap<>();
        for (AttributeRow row : attributes) {
            pairsByTrace
                    .computeIfAbsent(row.traceId(), traceId -> new HashSet<>())
                    .add(new KeyValue(row.key(), row.value()));
        }
        Map<UUID, List<ImportantTraceRule>> matched = new LinkedHashMap<>();
        for (ImportantTraceRule rule : enabledRules) {
            for (Map.Entry<UUID, Set<KeyValue>> entry : pairsByTrace.entrySet()) {
                if (entry.getValue().containsAll(rule.criteria())) {
                    matched.computeIfAbsent(entry.getKey(), traceId -> new ArrayList<>())
                            .add(rule);
                }
            }
        }
        return matched;
    }
}
