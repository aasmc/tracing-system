package ru.aasmc.tracing.collector.persistence;

/** Скалярный результат: число различных сущностей и число имеющих хотя бы одну ошибку. */
public record AnalyticsAggregate(long count, long errorCount) {

    public static final AnalyticsAggregate ZERO = new AnalyticsAggregate(0, 0);

    public AnalyticsAggregate {
        if (count < 0 || errorCount < 0 || errorCount > count) {
            throw new IllegalArgumentException("invalid analytics aggregate");
        }
    }
}
