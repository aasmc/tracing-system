package ru.aasmc.tracing.collector.query;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Неизменяемые ограничения окон аналитики из {@code tcs.analytics}. Все длительности положительны, пресеты не
 * повторяются, а значение по умолчанию и каждый пресет не превышают соответствующий максимум. Нарушение роняет
 * связывание конфигурации и старт приложения.
 *
 * @param defaultWindow обычный период по умолчанию
 * @param windowPresets пресеты обычного периода в настроенном порядке
 * @param maxWindow наибольший обычный период
 * @param importantDefaultWindow период важных данных по умолчанию
 * @param importantWindowPresets пресеты периода важных данных в настроенном порядке
 * @param importantMaxWindow наибольший период важных данных
 */
@ConfigurationProperties("tcs.analytics")
public record AnalyticsQueryProperties(
        @DefaultValue("1h") Duration defaultWindow,
        @DefaultValue("1m,5m,15m,30m,1h") List<Duration> windowPresets,
        @DefaultValue("1h") Duration maxWindow,
        @DefaultValue("24h") Duration importantDefaultWindow,
        @DefaultValue("5m,15m,1h,6h,24h") List<Duration> importantWindowPresets,
        @DefaultValue("168h") Duration importantMaxWindow) {

    public AnalyticsQueryProperties {
        Objects.requireNonNull(defaultWindow, "defaultWindow");
        Objects.requireNonNull(maxWindow, "maxWindow");
        Objects.requireNonNull(importantDefaultWindow, "importantDefaultWindow");
        Objects.requireNonNull(importantMaxWindow, "importantMaxWindow");
        windowPresets = validated("ordinary", defaultWindow, windowPresets, maxWindow);
        importantWindowPresets =
                validated("important", importantDefaultWindow, importantWindowPresets, importantMaxWindow);
    }

    private static List<Duration> validated(
            String kind, Duration defaultWindow, List<Duration> presets, Duration maxWindow) {
        requirePositive(kind + " max window", maxWindow);
        requirePositive(kind + " default window", defaultWindow);
        if (defaultWindow.compareTo(maxWindow) > 0) {
            throw new IllegalArgumentException(kind + " default window must not exceed max window");
        }
        Objects.requireNonNull(presets, "windowPresets");
        List<Duration> copy = List.copyOf(presets);
        for (Duration preset : copy) {
            requirePositive(kind + " window preset", preset);
            if (preset.compareTo(maxWindow) > 0) {
                throw new IllegalArgumentException(kind + " window preset must not exceed max window");
            }
        }
        if (new HashSet<>(copy).size() != copy.size()) {
            throw new IllegalArgumentException(kind + " window presets must not contain duplicates");
        }
        return copy;
    }

    private static void requirePositive(String name, Duration duration) {
        Objects.requireNonNull(duration, name);
        if (!duration.isPositive()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }
}
