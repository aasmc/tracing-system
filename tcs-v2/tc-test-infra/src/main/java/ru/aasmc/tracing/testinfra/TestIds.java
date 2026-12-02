package ru.aasmc.tracing.testinfra;

import java.util.HexFormat;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Уникальные идентификаторы на тест: тесты изолируются уникальными данными, а не очисткой. Имена содержат порядковый
 * номер на всю JVM плюс случайный суффикс, поэтому уникальны между тестами, форками и переиспользуемыми контейнерами.
 */
public final class TestIds {

    private static final HexFormat HEX = HexFormat.of();
    private static final AtomicLong SEQUENCE = new AtomicLong();

    private TestIds() {}

    /** {@code prefix-<seq>-<random>}, пригодное как имя топика, группы потребителей или значение атрибута. */
    public static String name(String prefix) {
        return prefix + "-" + SEQUENCE.incrementAndGet() + "-"
                + HEX.toHexDigits(ThreadLocalRandom.current().nextInt());
    }

    /** Допустимое имя топика Kafka ({@code [a-zA-Z0-9._-]}, не более 249 символов). */
    public static String topic(String prefix) {
        return name(prefix).replaceAll("[^a-zA-Z0-9._-]", "_");
    }
}
