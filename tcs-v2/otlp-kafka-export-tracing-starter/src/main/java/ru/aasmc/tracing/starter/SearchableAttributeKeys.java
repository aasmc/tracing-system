package ru.aasmc.tracing.starter;

import java.util.Collection;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Ключи атрибутов, значения которых бэкенд трейсов должен индексировать для поиска. Потокобезопасен: ключи
 * добавляются перехватчиком аннотаций во время работы приложения и читаются при экспорте спанов.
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
