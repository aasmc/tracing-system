package ru.aasmc.tracing.collector.persistence;

import java.util.Objects;

/** Одна группа аналитики; сущность с несколькими значениями ключа учитывается один раз в каждой из них. */
public record AnalyticsGroup(String value, long count, long errorCount) {

    public AnalyticsGroup {
        Objects.requireNonNull(value, "value");
        if (count < 1 || errorCount < 0 || errorCount > count) {
            throw new IllegalArgumentException("invalid analytics group");
        }
    }
}
