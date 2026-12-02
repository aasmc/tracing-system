package ru.aasmc.tracing.collector.domain.attribute;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

/**
 * The attribute keys whose values are indexed for one record. Attributes with other keys are stored with their span
 * but cannot be searched for.
 *
 * @param keys the keys, an immutable copy
 */
public record SearchableKeys(Set<String> keys) {

    public SearchableKeys {
        keys = Set.copyOf(keys);
    }

    /**
     * The keys the record's producer declared searchable together with the keys configured as searchable for every
     * record.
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
