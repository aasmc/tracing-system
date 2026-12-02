package ru.aasmc.tracing.collector.query;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Настройка {@code tcs.retention.window}, общая с ingester'ом: сколько хранятся спаны. Чтение нуждается в ней,
 * чтобы обрезать начало диапазона поиска по началу окна хранения.
 *
 * @param window как долго хранятся спаны, отсчёт от времени их приёма
 */
@ConfigurationProperties("tcs.retention")
public record RetentionSettings(Duration window) {

    public RetentionSettings {
        if (window == null || window.isNegative() || window.isZero()) {
            throw new IllegalArgumentException("retention window must be a positive duration, got " + window);
        }
    }
}
