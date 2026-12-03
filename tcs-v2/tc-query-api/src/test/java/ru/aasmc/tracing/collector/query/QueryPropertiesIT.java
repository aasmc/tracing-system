package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/**
 * Проверки связывания {@link QueryProperties} и {@link RetentionSettings}: недопустимые лимиты роняют старт
 * контекста. Как и в проверках определений бизнес-операций, здесь {@link ApplicationContextRunner}, потому что
 * отказ старта нельзя проверить изнутри работающего контекста.
 */
class QueryPropertiesIT {

    private static final String[] VALID = {
        "tcs.query.statement-timeout=5s",
        "tcs.query.max-spans-per-trace=10000",
        "tcs.query.max-span-matches=10",
        "tcs.query.max-criteria=8",
        "tcs.query.default-page-size=20",
        "tcs.query.max-page-size=100",
        "tcs.query.clock-skew-allowance=1m",
        "tcs.query.attribute-keys-cache-ttl=30s",
        "tcs.query.fallback-health-cache-ttl=5s",
        "tcs.retention.window=1h"
    };

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(PropertiesConfig.class);

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({QueryProperties.class, RetentionSettings.class})
    static class PropertiesConfig {}

    @Test
    @DisplayName("корректные лимиты связываются")
    void given_validLimits_when_bound_then_propertiesAvailable() {
        runner.withPropertyValues(VALID).run(context -> {
            assertThat(context).hasNotFailed();
            QueryProperties properties = context.getBean(QueryProperties.class);
            assertThat(properties.maxCriteria()).isEqualTo(8);
            assertThat(properties.defaultPageSize()).isEqualTo(20);
            assertThat(context.getBean(RetentionSettings.class).window()).isEqualTo(Duration.ofHours(1));
        });
    }

    @Test
    @DisplayName("неположительный таймаут роняет старт контекста")
    void given_zeroTimeout_when_bound_then_contextFails() {
        runner.withPropertyValues(with("tcs.query.statement-timeout=0s"))
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("таймаут меньше миллисекунды роняет старт: PostgreSQL округлил бы его до нуля")
    void given_subMillisecondTimeout_when_bound_then_contextFails() {
        runner.withPropertyValues(with("tcs.query.statement-timeout=500us"))
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues(with("tcs.query.statement-timeout=1ms"))
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    @DisplayName("лимит, равный наибольшему int, роняет старт: запрос читает на одну строку больше")
    void given_intMaxLimit_when_bound_then_contextFails() {
        runner.withPropertyValues(with("tcs.query.max-spans-per-trace=" + Integer.MAX_VALUE))
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues(with("tcs.query.max-page-size=" + Integer.MAX_VALUE))
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues(with("tcs.query.max-spans-per-trace=" + (Integer.MAX_VALUE - 1)))
                .withPropertyValues(with("tcs.query.max-page-size=" + (Integer.MAX_VALUE - 1)))
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    @DisplayName("неположительный лимит роняет старт контекста")
    void given_zeroLimit_when_bound_then_contextFails() {
        runner.withPropertyValues(with("tcs.query.max-spans-per-trace=0"))
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("размер страницы по умолчанию больше максимума роняет старт контекста")
    void given_defaultPageAboveMax_when_bound_then_contextFails() {
        runner.withPropertyValues(with("tcs.query.default-page-size=200"))
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("неположительное окно хранения роняет старт контекста")
    void given_negativeWindow_when_bound_then_contextFails() {
        runner.withPropertyValues(with("tcs.retention.window=-1h"))
                .run(context -> assertThat(context).hasFailed());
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
