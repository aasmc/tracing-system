package ru.aasmc.tracing.collector.testmodel.domain;

import java.time.Instant;
import ru.aasmc.tracing.collector.domain.trace.EpochNanos;

/** Времена спанов для тестов, преобразованные без производственных методов {@code EpochNanos} (которые тестируются). */
public final class TestTime {

    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    private TestTime() {}

    public static EpochNanos at(Instant instant) {
        return new EpochNanos(
                Math.addExact(Math.multiplyExact(instant.getEpochSecond(), NANOS_PER_SECOND), instant.getNano()));
    }
}
