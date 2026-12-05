package ru.aasmc.tracing.collector.domain.criteria;

import static ru.aasmc.tracing.collector.domain.DomainViolationException.require;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import ru.aasmc.tracing.collector.domain.ViolationCode;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;

/** Общие правила упорядоченных точных критериев над индексируемыми атрибутами. */
public final class AttributeCriteria {

    /** Наибольшее число критериев в одной настройке. */
    public static final int MAX_SIZE = 20;

    private AttributeCriteria() {}

    /**
     * Проверяет и защитно копирует критерии. Порядок элементов сохраняется: он определяет порядок их хранения и
     * отображения. Повтор одной пары ключ/значение запрещён; один ключ с разными значениями допустим.
     *
     * @param criteria критерии; пустой список разрешён, его содержательность проверяет владеющая настройка
     * @param violationCode код ошибки владеющей настройки
     * @return неизменяемая копия в исходном порядке
     */
    public static List<KeyValue> validated(List<KeyValue> criteria, ViolationCode violationCode) {
        Objects.requireNonNull(criteria, "criteria");
        Objects.requireNonNull(violationCode, "violationCode");
        criteria.forEach(criterion -> Objects.requireNonNull(criterion, "criterion"));
        require(criteria.size() <= MAX_SIZE, violationCode, "at most " + MAX_SIZE + " criteria are allowed");
        require(
                criteria.stream()
                        .noneMatch(criterion ->
                                criterion.key().isBlank() || criterion.value().isBlank()),
                violationCode,
                "criterion keys and values must not be blank");
        require(
                new HashSet<>(criteria).size() == criteria.size(),
                violationCode,
                "criteria must not contain duplicate key/value pairs");
        return List.copyOf(criteria);
    }
}
