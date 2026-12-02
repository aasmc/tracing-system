package ru.aasmc.tracing.collector.domain.trace;

import java.util.Objects;
import ru.aasmc.tracing.collector.domain.attribute.Attributes;

/**
 * Библиотека инструментации, породившая группу спанов.
 *
 * @param name имя библиотеки; {@code ""}, если его нет
 * @param version версия библиотеки; {@code ""}, если её нет
 * @param attributes атрибуты области видимости
 */
public record InstrumentationScope(String name, String version, Attributes attributes) {

    public InstrumentationScope {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(attributes, "attributes");
    }
}
