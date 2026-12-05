package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** Проверки fail-fast связывания окон аналитики и ISO-8601 представления options. */
class AnalyticsQueryPropertiesIT {

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(PropertiesConfig.class);

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AnalyticsQueryProperties.class)
    static class PropertiesConfig {}

    @Test
    @DisplayName("без настроек применяются принятые окна по умолчанию")
    void given_noProperties_when_bound_then_defaults() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            AnalyticsOptionsResponse options =
                    AnalyticsOptionsResponse.from(context.getBean(AnalyticsQueryProperties.class));
            assertThat(options.defaultWindow()).isEqualTo("PT1H");
            assertThat(options.maxWindow()).isEqualTo("PT1H");
            assertThat(options.windowPresets()).containsExactly("PT1M", "PT5M", "PT15M", "PT30M", "PT1H");
            assertThat(options.importantDefaultWindow()).isEqualTo("PT24H");
            assertThat(options.importantMaxWindow()).isEqualTo("PT168H");
            assertThat(options.importantWindowPresets()).containsExactly("PT5M", "PT15M", "PT1H", "PT6H", "PT24H");
        });
    }

    @Test
    @DisplayName("корректные собственные окна сохраняют порядок и допускают границу, равную максимуму")
    void given_customWindows_when_bound_then_valuesRetained() {
        runner.withPropertyValues(
                        "tcs.analytics.default-window=30m",
                        "tcs.analytics.window-presets=30m,2h",
                        "tcs.analytics.max-window=2h",
                        "tcs.analytics.important-default-window=48h",
                        "tcs.analytics.important-window-presets=24h,48h",
                        "tcs.analytics.important-max-window=48h")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    AnalyticsQueryProperties properties = context.getBean(AnalyticsQueryProperties.class);
                    assertThat(properties.defaultWindow()).isEqualTo(Duration.ofMinutes(30));
                    assertThat(properties.windowPresets()).containsExactly(Duration.ofMinutes(30), Duration.ofHours(2));
                    assertThat(properties.importantDefaultWindow()).isEqualTo(Duration.ofHours(48));
                    assertThat(properties.importantWindowPresets())
                            .containsExactly(Duration.ofHours(24), Duration.ofHours(48));
                });
    }

    @Test
    @DisplayName("нулевые и отрицательные обычные и важные длительности роняют старт")
    void given_nonPositiveDurations_when_bound_then_contextFails() {
        for (String property : new String[] {
            "tcs.analytics.default-window=0s",
            "tcs.analytics.max-window=-1h",
            "tcs.analytics.window-presets=1m,0s",
            "tcs.analytics.important-default-window=-24h",
            "tcs.analytics.important-max-window=0s",
            "tcs.analytics.important-window-presets=1h,-1m"
        }) {
            runner.withPropertyValues(property)
                    .run(context -> assertThat(context).hasFailed());
        }
    }

    @Test
    @DisplayName("повторные пресеты обычного и важного окна роняют старт")
    void given_duplicatePresets_when_bound_then_contextFails() {
        runner.withPropertyValues("tcs.analytics.window-presets=1m,5m,1m")
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("tcs.analytics.important-window-presets=1h,6h,1h")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("значение по умолчанию или пресет больше максимума роняют старт")
    void given_windowAboveMaximum_when_bound_then_contextFails() {
        for (String property : new String[] {
            "tcs.analytics.default-window=2h",
            "tcs.analytics.window-presets=1m,2h",
            "tcs.analytics.important-default-window=169h",
            "tcs.analytics.important-window-presets=24h,169h"
        }) {
            runner.withPropertyValues(property)
                    .run(context -> assertThat(context).hasFailed());
        }
    }
}
