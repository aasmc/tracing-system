package ru.aasmc.tracing.collector.domain.attribute;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

/**
 * Ключи атрибутов, значения которых индексируются для одной записи. Атрибуты с другими ключами хранятся вместе со
 * своим спаном, но не могут быть найдены поиском.
 *
 * @param keys ключи, неизменяемая копия
 */
public record SearchableKeys(Set<String> keys) {

    public SearchableKeys {
        keys = Set.copyOf(keys);
    }

    /**
     * Ключи, объявленные искомыми производителем записи, вместе с ключами, настроенными как искомые для каждой
     * записи.
     */
    public static SearchableKeys of(Collection<String> declaredByProducer, Collection<String> configured) {
        Set<String> keys = new HashSet<>(declaredByProducer);
        keys.addAll(configured);
        return new SearchableKeys(keys);
    }

    public boolean contains(String key) {
        return keys.contains(key);
    }
}
