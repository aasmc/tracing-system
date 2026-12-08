package ru.aasmc.tracing.collector.query;

import java.time.Duration;
import java.time.Instant;
import org.springframework.boot.context.properties.ConfigurationProperties;
import ru.aasmc.tracing.collector.opensearch.schema.IndexNames;

/**
 * Общие с ingester настройки ordinary retention. Window ограничивает чтение, а partitionWidth нужен для realtime
 * resource GET в том же concrete bucket, куда writer поместил документ.
 *
 * @param window как долго хранятся спаны, отсчёт от времени их приёма
 * @param partitionWidth ширина UTC bucket; по умолчанию 10 минут
 */
@ConfigurationProperties("tcs.retention")
public record RetentionSettings(Duration window, Duration partitionWidth) {

    public RetentionSettings {
        if (window == null || window.isNegative() || window.isZero()) {
            throw new IllegalArgumentException("retention window must be a positive duration, got " + window);
        }
        if (partitionWidth == null) {
            partitionWidth = IndexNames.BUCKET_DURATION;
        }
        IndexNames.bucket("tc-span-v1-", Instant.EPOCH, partitionWidth);
    }
}
