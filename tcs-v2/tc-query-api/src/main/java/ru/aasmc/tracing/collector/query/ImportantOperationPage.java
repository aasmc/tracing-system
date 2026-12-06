package ru.aasmc.tracing.collector.query;

import java.util.List;
import org.jspecify.annotations.Nullable;

/** Страница важных операций; {@code nextCursor = null} означает отсутствие следующей страницы. */
public record ImportantOperationPage(
        List<ImportantOperationView> operations, @Nullable String nextCursor) {

    public ImportantOperationPage {
        operations = List.copyOf(operations);
    }
}
