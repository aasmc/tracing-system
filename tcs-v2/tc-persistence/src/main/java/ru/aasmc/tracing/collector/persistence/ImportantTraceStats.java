package ru.aasmc.tracing.collector.persistence;

/** Число живых важных трейсов и число содержащих ошибки. */
public record ImportantTraceStats(long total, long errors) {}
