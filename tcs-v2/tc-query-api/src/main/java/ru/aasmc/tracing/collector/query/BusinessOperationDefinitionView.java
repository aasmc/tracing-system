package ru.aasmc.tracing.collector.query;

import java.util.List;
import java.util.Objects;

/**
 * Описание настроенного вида бизнес-операции для клиентов API.
 *
 * @param name уникальное имя, например {@code idp.login}
 * @param description текст для людей; пустая строка, если его нет
 * @param keys ключи корреляции; первый — первичный, его значения идентифицируют операцию для людей
 */
public record BusinessOperationDefinitionView(String name, String description, List<Key> keys) {

    public BusinessOperationDefinitionView {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(description, "description");
        keys = List.copyOf(keys);
    }

    /**
     * Один ключ корреляции определения.
     *
     * @param key ключ атрибута
     * @param seenInWindow встречался ли ключ в индексе атрибутов за окно хранения; {@code false} выдаёт
     *     рассогласованную настройку: обход не сможет преследовать ключ, который продюсеры не помечают как
     *     поисковый
     */
    public record Key(String key, boolean seenInWindow) {

        public Key {
            Objects.requireNonNull(key, "key");
        }
    }
}
