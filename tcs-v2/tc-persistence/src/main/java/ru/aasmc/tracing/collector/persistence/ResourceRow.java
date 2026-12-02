package ru.aasmc.tracing.collector.persistence;

import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Одна строка таблицы ресурсов: отдельный OTLP-ресурс, хранимый один раз и разделяемый всеми спанами, которые
 * его несут.
 *
 * @param hash хеш ресурса: первые 8 байт SHA-256 от закодированного ресурса и его schema URL, как знаковое
 *     big-endian long
 * @param attributesJson атрибуты ресурса в виде JSON-объекта
 * @param schemaUrl OTLP schema URL ресурса или {@code null}, если его нет
 * @param seenAt наибольшее время приёма среди спанов ресурса в записанном пакете; {@code null}, если строка
 *     прочитана обратно, потому что чтение это поле не выбирает
 */
public record ResourceRow(
        long hash,
        String attributesJson,
        @Nullable String schemaUrl,
        @Nullable Instant seenAt) {

    public ResourceRow {
        Objects.requireNonNull(attributesJson, "attributesJson");
    }
}
