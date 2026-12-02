package ru.aasmc.tracing.starter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.OpenTelemetryTracingAutoConfiguration;
import org.springframework.boot.opentelemetry.autoconfigure.OpenTelemetrySdkAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

class OtlpKafkaTracingAutoConfigurationTests {

    /** Здесь нет брокера; ничто в этих тестах не отправляет ему записи. */
    private static final String UNREACHABLE_BROKER = "localhost:29092";

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(OtlpKafkaTracingAutoConfiguration.class))
            .withPropertyValues("tcs.tracing.kafka.bootstrap-servers=" + UNREACHABLE_BROKER);

    @Test
    @DisplayName("the exporter and the advisor are registered; producer settings bind to tcs.tracing.kafka")
    void given_defaults_when_contextStarts_then_exporterAdvisorAndProducerSettings() {
        contextRunner
                .withPropertyValues(
                        "tcs.tracing.topic=idp-traces",
                        "tcs.tracing.kafka.producer.batch-size=65536",
                        "tcs.tracing.kafka.producer.properties[linger.ms]=10")
                .run(context -> {
                    assertThat(context).hasSingleBean(KafkaSpanExporter.class);
                    assertThat(context.getBean("traceAttributeAdvisor")).isInstanceOf(DefaultPointcutAdvisor.class);
                    OtlpKafkaTracingProperties properties = context.getBean(OtlpKafkaTracingProperties.class);
                    assertThat(properties.getTopic()).isEqualTo("idp-traces");
                    assertThat(properties.getKafka().buildProducerProperties())
                            .containsEntry(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, List.of(UNREACHABLE_BROKER))
                            .containsEntry(ProducerConfig.ACKS_CONFIG, "all")
                            .containsEntry(ProducerConfig.RETRIES_CONFIG, Integer.MAX_VALUE)
                            .containsEntry(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true")
                            .containsEntry(ProducerConfig.MAX_BLOCK_MS_CONFIG, "5000")
                            .containsEntry(ProducerConfig.BATCH_SIZE_CONFIG, 65536)
                            .containsEntry(ProducerConfig.LINGER_MS_CONFIG, "10");
                });
    }

    @Test
    @DisplayName("the metadata wait while the broker is unreachable can be configured")
    void given_maxBlockConfigured_when_contextStarts_then_configuredValueUsed() {
        contextRunner
                .withPropertyValues("tcs.tracing.kafka.producer.properties[max.block.ms]=1000")
                .run(context -> assertThat(context.getBean(OtlpKafkaTracingProperties.class)
                                .getKafka()
                                .buildProducerProperties())
                        .containsEntry(ProducerConfig.MAX_BLOCK_MS_CONFIG, "1000"));
    }

    @Test
    @DisplayName("configured keys and baggage tag fields are searchable from the start")
    void given_configuredKeysAndBaggageTagFields_when_contextStarts_then_allSearchable() {
        contextRunner
                .withPropertyValues(
                        "tcs.tracing.searchable-attribute-keys=user_id,client_id",
                        "management.tracing.baggage.tag-fields=idp.auth_session_id")
                .run(context -> {
                    SearchableAttributeKeys keys = context.getBean(SearchableAttributeKeys.class);

                    assertThat(keys.contains("user_id")).isTrue();
                    assertThat(keys.contains("client_id")).isTrue();
                    assertThat(keys.contains("idp.auth_session_id")).isTrue();
                    assertThat(keys.contains("otp.attempt")).isFalse();
                });
    }

    @Test
    @DisplayName("with export disabled there is no exporter, but annotations still set attributes")
    void given_exportDisabled_when_contextStarts_then_noExporterButAdvisorAndKeys() {
        contextRunner.withPropertyValues("tcs.tracing.enabled=false").run(context -> {
            assertThat(context).doesNotHaveBean(KafkaSpanExporter.class);
            assertThat(context).hasSingleBean(SearchableAttributeKeys.class);
            assertThat(context).hasBean("traceAttributeAdvisor");
        });
    }

    @Test
    @DisplayName("beans defined by the application win over the starter's")
    void given_userBeans_when_contextStarts_then_starterBacksOff() {
        contextRunner.withUserConfiguration(UserBeans.class).run(context -> {
            assertThat(context.getBean(SearchableAttributeKeys.class)).isSameAs(UserBeans.KEYS);
            assertThat(context.getBean(KafkaSpanExporter.class)).isSameAs(UserBeans.EXPORTER);
            assertThat(context.getBean("traceAttributeAdvisor")).isSameAs(UserBeans.ADVISOR);
        });
    }

    @Test
    @DisplayName("Spring Boot's batch span processor feeds the exporter: a finished span becomes a Kafka record")
    void given_bootTracingAutoConfiguration_when_spanEnds_then_exportedThroughBootsProcessor() {
        RecordingKafkaTemplate kafka = RecordingKafkaTemplate.create();
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        OpenTelemetrySdkAutoConfiguration.class,
                        OpenTelemetryTracingAutoConfiguration.class,
                        OtlpKafkaTracingAutoConfiguration.class))
                // значение по умолчанию из слушателя окружения; сам Spring Boot сэмплирует 10 %
                .withPropertyValues("management.tracing.sampling.probability=1.0")
                .withBean(
                        KafkaSpanExporter.class,
                        () -> new KafkaSpanExporter(kafka, "otlp-traces", new SearchableAttributeKeys(List.of())))
                .run(context -> {
                    assertThat(context).hasSingleBean(BatchSpanProcessor.class);
                    SdkTracerProvider tracerProvider = context.getBean(SdkTracerProvider.class);

                    Span span =
                            tracerProvider.get("test").spanBuilder("request").startSpan();
                    span.end();
                    CompletableResultCode flushed = tracerProvider.forceFlush();
                    await().atMost(Duration.ofSeconds(5))
                            .until(() -> !kafka.sent().isEmpty());
                    kafka.acknowledgeAll();

                    assertThat(flushed.join(5, TimeUnit.SECONDS).isSuccess()).isTrue();
                    assertThat(kafka.sent())
                            .singleElement()
                            .satisfies(record -> assertThat(record.key())
                                    .isEqualTo(span.getSpanContext().getTraceId()));
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class UserBeans {

        static final SearchableAttributeKeys KEYS = new SearchableAttributeKeys(List.of("tenant"));
        static final KafkaSpanExporter EXPORTER =
                new KafkaSpanExporter(RecordingKafkaTemplate.create(), "my-traces", KEYS);
        static final DefaultPointcutAdvisor ADVISOR = new DefaultPointcutAdvisor();

        @Bean
        SearchableAttributeKeys searchableAttributeKeys() {
            return KEYS;
        }

        @Bean
        KafkaSpanExporter kafkaSpanExporter() {
            return EXPORTER;
        }

        @Bean
        static DefaultPointcutAdvisor traceAttributeAdvisor() {
            return ADVISOR;
        }
    }
}
