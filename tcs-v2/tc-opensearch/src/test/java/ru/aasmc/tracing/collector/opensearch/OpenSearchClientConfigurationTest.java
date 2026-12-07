package ru.aasmc.tracing.collector.opensearch;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.transport.OpenSearchTransport;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Проверяет отложенную регистрацию клиента без обращения к OpenSearch server или тестовым property registrar. */
class OpenSearchClientConfigurationTest {

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(OpenSearchClientConfiguration.class);

    @Test
    @DisplayName("Без URI приложение стартует без OpenSearch server и без client/transport/health beans")
    void given_noOpenSearchProperties_when_contextStarts_then_clientIsNotRequired() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBeanNamesForType(OpenSearchClient.class)).isEmpty();
            assertThat(context.getBeanNamesForType(OpenSearchTransport.class)).isEmpty();
            assertThat(context.getBeanNamesForType(HealthIndicator.class)).isEmpty();
        });
    }

    @Test
    @DisplayName("Явно заданный URI по-прежнему требует production credentials")
    void given_uriWithoutCredentials_when_contextStarts_then_secureValidationStillFails() {
        runner.withPropertyValues("tcs.opensearch.uris=http://localhost:9200")
                .run(context -> assertThat(context)
                        .hasFailed()
                        .getFailure()
                        .hasStackTraceContaining(
                                "tcs.opensearch.username and password are required outside insecure test mode"));
    }
}
