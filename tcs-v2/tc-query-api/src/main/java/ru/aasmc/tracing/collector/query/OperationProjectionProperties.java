package ru.aasmc.tracing.collector.query;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Ограничения background projector: включение, период опроса и наибольший batch на definition за тик. */
@ConfigurationProperties("tcs.operation-projection")
public record OperationProjectionProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("1s") Duration pollInterval,
        @DefaultValue("100") int batchSize) {

    public OperationProjectionProperties {
        if (pollInterval == null || !pollInterval.isPositive()) {
            throw new IllegalArgumentException("operation projection poll interval must be positive");
        }
        if (batchSize < 1) {
            throw new IllegalArgumentException("operation projection batch size must be positive");
        }
    }
}
