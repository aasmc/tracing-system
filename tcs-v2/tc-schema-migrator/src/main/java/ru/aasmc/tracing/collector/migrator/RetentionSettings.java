package ru.aasmc.tracing.collector.migrator;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Насколько назад и вперёд от момента миграции создаются первые партиции, чтобы первый запуск ingester'а нашёл
 * партиции до того, как отработает его собственное обслуживание.
 *
 * @param window как долго хранятся спаны
 * @param partitionsAhead насколько дальше текущего момента создаются партиции
 * @param partitionWidth временной размер одной партиции
 */
@ConfigurationProperties("tcs.retention")
public record RetentionSettings(Duration window, Duration partitionsAhead, Duration partitionWidth) {}
