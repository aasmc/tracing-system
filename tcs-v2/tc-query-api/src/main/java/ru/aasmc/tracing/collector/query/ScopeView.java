package ru.aasmc.tracing.collector.query;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Область видимости инструментации, породившей спан.
 *
 * @param name имя области видимости, обычно имя библиотеки инструментации
 * @param version версия библиотеки или {@code null}, если она не задана
 */
public record ScopeView(String name, @Nullable String version) {

    public ScopeView {
        Objects.requireNonNull(name, "name");
    }
}
