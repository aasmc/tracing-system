package ru.aasmc.tracing.collector.query;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;

/**
 * Разобранные и проверенные критерии одного поиска трейсов по атрибутам. Создаётся только через
 * {@link AttributeSearch#parseCriteria}: там же применяются настроенные ограничения и сообщаются предупреждения.
 *
 * @param criteria критерии «ключ-значение», не пусто, без повторов; трейс совпадает, когда его спаны вместе
 *     несут значение каждого критерия
 * @param from наиболее раннее время начала подошедшего спана, включительно; не раньше начала окна хранения
 * @param to время начала, исключительно; равенство {@code from} означает заведомо пустой диапазон — так
 *     помечается диапазон, лежащий целиком раньше окна хранения
 * @param limit наибольшее число трейсов на странице, положительное
 * @param cursor позиция предыдущей страницы или {@code null} для первой страницы
 * @param warnings человекочитаемые предупреждения на английском о применённых послаблениях (например, начало
 *     диапазона обрезано по окну хранения); вызывающий показывает их клиенту, например заголовком ответа
 */
public record SearchCriteria(
        List<KeyValue> criteria,
        Instant from,
        Instant to,
        int limit,
        @Nullable Cursor cursor,
        List<String> warnings) {

    public SearchCriteria {
        criteria = List.copyOf(criteria);
        warnings = List.copyOf(warnings);
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (criteria.isEmpty()) {
            throw new IllegalArgumentException("at least one criterion is required");
        }
        if (to.isBefore(from)) {
            throw new IllegalArgumentException("from " + from + " is after to " + to);
        }
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be positive, got " + limit);
        }
    }
}
