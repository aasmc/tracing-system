package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import ru.aasmc.tracing.collector.domain.operation.WalkLimits;

/**
 * Проверки связывания {@link BusinessOperationProperties}: недопустимые определения роняют старт контекста.
 * Старт контекста нельзя проверить изнутри уже работающего контекста, поэтому вместо полного контекста модуля
 * здесь {@link ApplicationContextRunner}, поднимающий по контексту на случай.
 */
class BusinessOperationPropertiesIT {

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(PropertiesConfig.class);

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(BusinessOperationProperties.class)
    static class PropertiesConfig {}

    @Test
    @DisplayName("корректные определения связываются с ключами и границами обхода")
    void given_validDefinitions_when_bound_then_propertiesAvailable() {
        runner.withPropertyValues(
                        "tcs.business-operations.max-traces=200",
                        "tcs.business-operations.max-rounds=8",
                        "tcs.business-operations.definitions[0].name=idp.login",
                        "tcs.business-operations.definitions[0].description=One end-user login",
                        "tcs.business-operations.definitions[0].keys[0]=idp.auth_session_id",
                        "tcs.business-operations.definitions[0].keys[1]=oauth.authorization_code")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    BusinessOperationProperties properties = context.getBean(BusinessOperationProperties.class);
                    assertThat(properties.definitions()).hasSize(1);
                    assertThat(properties.definition("idp.login")).hasValueSatisfying(definition -> {
                        assertThat(definition.description()).isEqualTo("One end-user login");
                        assertThat(definition.keys())
                                .containsExactly("idp.auth_session_id", "oauth.authorization_code");
                    });
                    assertThat(properties.walkLimits()).isEqualTo(new WalkLimits(200, 8));
                });
    }

    @Test
    @DisplayName("два определения с одним именем роняют старт контекста")
    void given_duplicateNames_when_bound_then_contextFails() {
        runner.withPropertyValues(
                        "tcs.business-operations.max-traces=200",
                        "tcs.business-operations.max-rounds=8",
                        "tcs.business-operations.definitions[0].name=idp.login",
                        "tcs.business-operations.definitions[0].description=password",
                        "tcs.business-operations.definitions[0].keys[0]=idp.auth_session_id",
                        "tcs.business-operations.definitions[1].name=idp.login",
                        "tcs.business-operations.definitions[1].description=token",
                        "tcs.business-operations.definitions[1].keys[0]=oauth.authorization_code")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context).getFailure().hasRootCauseInstanceOf(IllegalArgumentException.class);
                });
    }

    @Test
    @DisplayName("определение без ключей роняет старт контекста")
    void given_noKeys_when_bound_then_contextFails() {
        runner.withPropertyValues(
                        "tcs.business-operations.max-traces=200",
                        "tcs.business-operations.max-rounds=8",
                        "tcs.business-operations.definitions[0].name=idp.login",
                        "tcs.business-operations.definitions[0].description=password")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context).getFailure().hasRootCauseInstanceOf(IllegalArgumentException.class);
                });
    }

    @Test
    @DisplayName("пустой ключ роняет старт контекста")
    void given_blankKey_when_bound_then_contextFails() {
        runner.withPropertyValues(
                        "tcs.business-operations.max-traces=200",
                        "tcs.business-operations.max-rounds=8",
                        "tcs.business-operations.definitions[0].name=idp.login",
                        "tcs.business-operations.definitions[0].description=password",
                        "tcs.business-operations.definitions[0].keys[0]=")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context).getFailure().hasRootCauseInstanceOf(IllegalArgumentException.class);
                });
    }

    @Test
    @DisplayName("повторный ключ в одном определении роняет старт контекста")
    void given_repeatedKey_when_bound_then_contextFails() {
        runner.withPropertyValues(
                        "tcs.business-operations.max-traces=200",
                        "tcs.business-operations.max-rounds=8",
                        "tcs.business-operations.definitions[0].name=idp.login",
                        "tcs.business-operations.definitions[0].description=password",
                        "tcs.business-operations.definitions[0].keys[0]=idp.auth_session_id",
                        "tcs.business-operations.definitions[0].keys[1]=idp.auth_session_id")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context).getFailure().hasRootCauseInstanceOf(IllegalArgumentException.class);
                });
    }
}
