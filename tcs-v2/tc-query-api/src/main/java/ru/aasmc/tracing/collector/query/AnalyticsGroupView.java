package ru.aasmc.tracing.collector.query;

/** Значение группы, число различных сущностей и число ошибочных среди них. */
public record AnalyticsGroupView(String value, long count, long errorCount) {}
