package ru.aasmc.tracing.collector.domain.operation;

import static ru.aasmc.tracing.collector.domain.DomainViolationException.require;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import ru.aasmc.tracing.collector.domain.ViolationCode;

/**
 * A kind of business operation, such as one user login, that spans several traces. Traces belong to the same
 * operation when they share a value of one of the definition's correlation keys.
 *
 * <p>Rules ({@code INVALID_OPERATION_DEFINITION}): the name is not blank; there is at least one key; keys are not
 * blank and not repeated.
 *
 * @param name unique name, e.g. {@code idp.login}
 * @param description text for people; {@code ""} when there is none
 * @param keys the correlation keys, an immutable copy; the first is the primary key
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

    /** The first key. Its values identify an operation to people, e.g. a login session id. */
    public String primaryKey() {
        return keys.getFirst();
    }

    public boolean hasKey(String key) {
        return keys.contains(key);
    }
}
