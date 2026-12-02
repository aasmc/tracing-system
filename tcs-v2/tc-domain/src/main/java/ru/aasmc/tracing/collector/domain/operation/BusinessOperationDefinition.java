package ru.aasmc.tracing.collector.domain.operation;

import static ru.aasmc.tracing.collector.domain.DomainViolationException.require;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import ru.aasmc.tracing.collector.domain.ViolationCode;

/**
 * Вид бизнес-операции, например один вход пользователя, охватывающий несколько трейсов. Трейсы принадлежат одной
 * операции, когда они разделяют значение одного из ключей корреляции определения.
 *
 * <p>Правила ({@code INVALID_OPERATION_DEFINITION}): имя не пустое; есть хотя бы один ключ; ключи не пустые и не
 * повторяются.
 *
 * @param name уникальное имя, например {@code idp.login}
 * @param description текст для людей; {@code ""}, если его нет
 * @param keys ключи корреляции, неизменяемая копия; первый — первичный ключ
 */
public record BusinessOperationDefinition(String name, String description, List<String> keys) {

    public BusinessOperationDefinition {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(description, "description");
        keys.forEach(key -> Objects.requireNonNull(key, "key"));
        require(
                !name.isBlank(),
                ViolationCode.INVALID_OPERATION_DEFINITION,
                "business operation definition without a name");
        require(
                !keys.isEmpty(),
                ViolationCode.INVALID_OPERATION_DEFINITION,
                "business operation definition " + name + " has no keys");
        require(
                keys.stream().noneMatch(String::isBlank),
                ViolationCode.INVALID_OPERATION_DEFINITION,
                "business operation definition " + name + " has a blank key");
        require(
                new HashSet<>(keys).size() == keys.size(),
                ViolationCode.INVALID_OPERATION_DEFINITION,
                "business operation definition " + name + " repeats a key: " + keys);
        keys = List.copyOf(keys);
    }

    /** Первый ключ. Его значения идентифицируют операцию для людей, например идентификатор сессии входа. */
    public String primaryKey() {
        return keys.getFirst();
    }

    public boolean hasKey(String key) {
        return keys.contains(key);
    }
}
