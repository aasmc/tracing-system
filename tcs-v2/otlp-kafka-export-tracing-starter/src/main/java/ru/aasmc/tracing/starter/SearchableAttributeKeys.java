package ru.aasmc.tracing.starter;

import java.util.Collection;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The attribute keys whose values the trace backend should index for search. Thread-safe: keys are added while spans
 * are being exported.
 */
public final class SearchableAttributeKeys {

    private final Set<String> keys = ConcurrentHashMap.newKeySet();

    public SearchableAttributeKeys(Collection<String> initialKeys) {
        keys.addAll(initialKeys);
    }

    public void add(String key) {
        keys.add(key);
    }

    public boolean contains(String key) {
        return keys.contains(key);
    }
}
