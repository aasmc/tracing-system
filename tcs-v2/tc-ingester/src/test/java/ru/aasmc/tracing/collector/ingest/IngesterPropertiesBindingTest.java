package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/**
 * Проверки связывания {@link IngesterProperties}: недопустимые значения роняют старт контекста, поэтому
 * проверяются через {@link ApplicationContextRunner} — отказ старта нельзя увидеть изнутри работающего контекста.
 */
class IngesterPropertiesBindingTest {

    private static final String[] VALID = {
        "tcs.ingest.topic=otlp-traces",
        "tcs.ingest.dead-letter-topic=otlp-traces.dlq",
        "tcs.ingest.dead-letter-send-timeout=10s",
        "tcs.ingest.retry-max-interval=30s",
        "tcs.ingest.future-timestamp-tolerance=5m",
        "tcs.indexing.additional-keys=",
        "tcs.indexing.max-value-length=256",
        "tcs.indexing.max-values-per-span=64",
        "tcs.retention.window=1h",
        "tcs.retention.partition-width=10m",
        "tcs.retention.partitions-ahead=30m",
        "tcs.retention.drop-grace=1m",
        "tcs.retention.drop-lock-timeout=2s",
        "tcs.retention.maintenance-interval=1m",
        "tcs.retention.resource-refresh-interval=10m",
        "tcs.important.backfill-batch-size=500",
        "tcs.important.cleanup-batch-size=1000"
    };

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(PropertiesConfig.class);

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(IngesterProperties.class)
    static class PropertiesConfig {}

    @Test
    @DisplayName("корректные настройки приёма связываются")
    void given_validSettings_when_bound_then_propertiesAvailable() {
        runner.withPropertyValues(VALID).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(IngesterProperties.class).retention().dropLockTimeout())
                    .isEqualTo(java.time.Duration.ofSeconds(2));
        });
    }

    @Test
    @DisplayName("таймаут блокировки меньше миллисекунды роняет старт: PostgreSQL округлил бы его до нуля")
    void given_subMillisecondDropLockTimeout_when_bound_then_contextFails() {
        runner.withPropertyValues(with("tcs.retention.drop-lock-timeout=500us"))
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues(with("tcs.retention.drop-lock-timeout=1ms"))
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    @DisplayName("таймаут мёртвой очереди: ноль, отрицательное и субмиллисекундное значения роняют старт")
    void given_invalidDeadLetterSendTimeout_when_bound_then_contextFails() {
        runner.withPropertyValues(with("tcs.ingest.dead-letter-send-timeout=0s"))
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues(with("tcs.ingest.dead-letter-send-timeout=-1s"))
                .run(context -> assertThat(context).hasFailed());
        // меньше миллисекунды — публикация отказывала бы немедленно
        runner.withPropertyValues(with("tcs.ingest.dead-letter-send-timeout=500us"))
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues(with("tcs.ingest.dead-letter-send-timeout=1ms"))
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    @DisplayName("пауза повторов: ноль, отрицательное и субмиллисекундное значения роняют старт")
    void given_invalidRetryMaxInterval_when_bound_then_contextFails() {
        runner.withPropertyValues(with("tcs.ingest.retry-max-interval=0s"))
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues(with("tcs.ingest.retry-max-interval=-1s"))
                .run(context -> assertThat(context).hasFailed());
        // меньше миллисекунды — горячий бесконечный цикл повторов
        runner.withPropertyValues(with("tcs.ingest.retry-max-interval=500us"))
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues(with("tcs.ingest.retry-max-interval=1ms"))
                .run(context -> assertThat(context).hasNotFailed());
    }

    private static String[] with(String override) {
        String[] values = new String[VALID.length];
        String key = override.substring(0, override.indexOf('='));
        for (int i = 0; i < VALID.length; i++) {
            values[i] = VALID[i].startsWith(key + "=") ? override : VALID[i];
        }
        return values;
    }
}
