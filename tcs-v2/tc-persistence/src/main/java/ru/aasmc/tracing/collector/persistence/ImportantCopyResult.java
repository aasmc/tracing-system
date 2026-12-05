package ru.aasmc.tracing.collector.persistence;

/**
 * Итог одного копирования важных трейсов — вход метрик после коммита.
 *
 * @param traces сколько трейсов обработано (новых совпадений и уже важных вместе)
 * @param spansCopied сколько строк спанов реально вставлено в долговременное хранилище
 */
public record ImportantCopyResult(int traces, int spansCopied) {

    public static final ImportantCopyResult EMPTY = new ImportantCopyResult(0, 0);

    public ImportantCopyResult {
        if (traces < 0 || spansCopied < 0) {
            throw new IllegalArgumentException("counts must not be negative");
        }
    }
}
