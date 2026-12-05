package ru.aasmc.tracing.collector.domain.important;

import static ru.aasmc.tracing.collector.domain.DomainViolationException.require;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import ru.aasmc.tracing.collector.domain.ViolationCode;
import ru.aasmc.tracing.collector.domain.criteria.AttributeCriteria;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;

/**
 * Сохранённое правило важности: все его критерии объединяются через {@code AND}, а разные включённые правила — через
 * {@code OR}. Правило обязано содержать хотя бы один критерий, чтобы случайно не пометить все принимаемые трейсы.
 *
 * @param id идентификатор настройки
 * @param name непустое имя для пользователя и снимков совпадений
 * @param retention срок хранения новых совпадений
 * @param enabled применяется ли правило к новым данным
 * @param version положительная версия для optimistic locking
 * @param createdAt время создания в UTC
 * @param updatedAt время последнего изменения в UTC, не раньше создания
 * @param criteria от одного до {@value AttributeCriteria#MAX_SIZE} уникальных критериев в исходном порядке
 */
public record ImportantTraceRule(
        UUID id,
        String name,
        ImportantTraceRetention retention,
        boolean enabled,
        long version,
        Instant createdAt,
        Instant updatedAt,
        List<KeyValue> criteria) {

    public ImportantTraceRule {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(retention, "retention");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        require(!name.isBlank(), ViolationCode.INVALID_IMPORTANT_TRACE_RULE, "rule name must not be blank");
        require(version > 0, ViolationCode.INVALID_IMPORTANT_TRACE_RULE, "rule version must be positive");
        require(
                !updatedAt.isBefore(createdAt),
                ViolationCode.INVALID_IMPORTANT_TRACE_RULE,
                "rule update time must not precede creation time");
        criteria = AttributeCriteria.validated(criteria, ViolationCode.INVALID_IMPORTANT_TRACE_RULE);
        require(
                !criteria.isEmpty(),
                ViolationCode.INVALID_IMPORTANT_TRACE_RULE,
                "important trace rule requires at least one criterion");
    }
}
