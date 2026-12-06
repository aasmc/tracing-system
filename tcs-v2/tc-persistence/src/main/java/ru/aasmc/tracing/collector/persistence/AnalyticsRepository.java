package ru.aasmc.tracing.collector.persistence;

import java.util.List;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;

/** Аналитические чтения по индексированным атрибутам и материализованной проекции операций. */
public interface AnalyticsRepository {

    AnalyticsAggregate traces(AnalyticsWindow window, List<KeyValue> criteria);

    /** Возвращает не более 21 группы, чтобы вызывающий мог ограничить ответ двадцатью и выставить truncation. */
    List<AnalyticsGroup> traceGroups(AnalyticsWindow window, List<KeyValue> criteria, String groupByKey);

    /** @param definitionName ограничение определения или {@code null} для всех определений. */
    AnalyticsAggregate operations(AnalyticsWindow window, List<KeyValue> criteria, @Nullable String definitionName);

    /** @param definitionName ограничение определения или {@code null} для всех определений. */
    List<AnalyticsGroup> operationGroups(
            AnalyticsWindow window, List<KeyValue> criteria, @Nullable String definitionName, String groupByKey);

    /** Подсказки только из индекса атрибутов, отсортированные по значению и ограниченные вызывающим. */
    List<String> attributeValues(String key, String prefix, int limit);
}
