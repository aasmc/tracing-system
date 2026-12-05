package ru.aasmc.tracing.collector.domain.analytics;

import static ru.aasmc.tracing.collector.domain.DomainViolationException.require;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.domain.ViolationCode;
import ru.aasmc.tracing.collector.domain.criteria.AttributeCriteria;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;

/**
 * Сохранённый аналитический виджет с точными критериями, объединяемыми через {@code AND}.
 *
 * <p>Для метрики {@link AnalyticsMetricType#OPERATIONS} отсутствующий {@code definitionName} означает все виды
 * операций, а заполненное значение ограничивает виджет одним определением. Для {@link AnalyticsMetricType#TRACES}
 * определение должно отсутствовать. Пустой список критериев означает все сущности выбранной метрики. Не более
 * {@value AttributeCriteria#MAX_SIZE} уникальных критериев хранятся в переданном порядке.
 *
 * @param id идентификатор настройки
 * @param name непустое имя для пользователя
 * @param metricType трейсы или бизнес-операции
 * @param definitionName имя определения операции или {@code null} для всех операций; для трейсов всегда {@code null}
 * @param groupByKey необязательный ключ группировки; {@code null}, если нужен один скалярный результат
 * @param position неотрицательная позиция в списке виджетов
 * @param enabled участвует ли виджет в вычислении дашборда
 * @param version положительная версия для optimistic locking
 * @param createdAt время создания в UTC
 * @param updatedAt время последнего изменения в UTC, не раньше создания
 * @param criteria неизменяемый упорядоченный список точных пар ключ/значение
 */
public record AnalyticsWidget(
        UUID id,
        String name,
        AnalyticsMetricType metricType,
        @Nullable String definitionName,
        @Nullable String groupByKey,
        int position,
        boolean enabled,
        long version,
        Instant createdAt,
        Instant updatedAt,
        List<KeyValue> criteria) {

    public AnalyticsWidget {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(metricType, "metricType");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        require(!name.isBlank(), ViolationCode.INVALID_ANALYTICS_WIDGET, "widget name must not be blank");
        require(position >= 0, ViolationCode.INVALID_ANALYTICS_WIDGET, "widget position must not be negative");
        require(version > 0, ViolationCode.INVALID_ANALYTICS_WIDGET, "widget version must be positive");
        require(
                !updatedAt.isBefore(createdAt),
                ViolationCode.INVALID_ANALYTICS_WIDGET,
                "widget update time must not precede creation time");
        require(
                groupByKey == null || !groupByKey.isBlank(),
                ViolationCode.INVALID_ANALYTICS_WIDGET,
                "group-by key must not be blank");
        if (metricType == AnalyticsMetricType.OPERATIONS) {
            require(
                    definitionName == null || !definitionName.isBlank(),
                    ViolationCode.INVALID_ANALYTICS_WIDGET,
                    "operation widget definition name must not be blank");
        } else {
            require(
                    definitionName == null,
                    ViolationCode.INVALID_ANALYTICS_WIDGET,
                    "trace widget must not have a definition name");
        }
        criteria = AttributeCriteria.validated(criteria, ViolationCode.INVALID_ANALYTICS_WIDGET);
    }
}
