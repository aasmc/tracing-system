package ru.aasmc.tracing.collector.query;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Ресурс, принёсший один или несколько спанов трейса: процесс, сервис и среда, из которых пришли спаны.
 * Одинаковые ресурсы хранятся один раз и разделяются спанами, поэтому представление трейса перечисляет ресурсы
 * отдельно, а спаны ссылаются на них по хешу.
 *
 * @param schemaUrl OTLP schema URL ресурса или {@code null}, если его нет
 * @param attributes атрибуты ресурса, неизменяемая копия; среди них {@code service.name}
 */
public record ResourceView(@Nullable String schemaUrl, List<AttributeView> attributes) {

    public ResourceView {
        attributes = List.copyOf(attributes);
    }
}
