package ru.aasmc.tracing.testinfra;

import java.util.HexFormat;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Unique identifiers per test: tests are isolated by unique data instead of cleanup. Names carry a JVM-wide
 * sequence number plus a random suffix, so they are unique across tests, forks and reused containers.
 */
public final class TestIds {

    private static final HexFormat HEX = HexFormat.of();
    private static final AtomicLong SEQUENCE = new AtomicLong();

    private TestIds() {}

    /** {@code prefix-<seq>-<random>}, usable as a topic, consumer group or attribute value. */
    public static String name(String prefix) {
        return prefix + "-" + SEQUENCE.incrementAndGet() + "-"
                + HEX.toHexDigits(ThreadLocalRandom.current().nextInt());
    }

    /** A valid Kafka topic name ({@code [a-zA-Z0-9._-]}, at most 249 characters). */
    public static String topic(String prefix) {
        return name(prefix).replaceAll("[^a-zA-Z0-9._-]", "_");
    }
}
