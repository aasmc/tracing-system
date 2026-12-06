package ru.aasmc.tracing.collector.persistence;

import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** Фильтр страницы важных операций; {@code definitionName = null} означает все определения. */
public record ImportantOperationFilter(@Nullable String definitionName, Instant from, Instant to, boolean errorsOnly) {

    public ImportantOperationFilter {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (!from.isBefore(to)) {
            throw new IllegalArgumentException("important operation filter requires from before to");
        }
    }
}
