package ru.aasmc.tracing.collector.persistence;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;

/**
 * Моменты времени внутри массивов параметров передаются текстом: кодировщик массивов PgJDBC представляет
 * {@code java.sql.Timestamp} в зоне JVM по умолчанию, а сервер читает его в зоне сессии; явный UTC-текст
 * исключает обе зависимости.
 */
final class UtcTimestampFormat {

    private static final DateTimeFormatter UTC_MICROS = new DateTimeFormatterBuilder()
            .appendPattern("yyyy-MM-dd HH:mm:ss")
            .appendFraction(ChronoField.NANO_OF_SECOND, 0, 6, true)
            .appendLiteral("+00")
            .toFormatter()
            .withZone(ZoneOffset.UTC);

    private UtcTimestampFormat() {}

    static String at(Instant instant) {
        return UTC_MICROS.format(instant);
    }
}
