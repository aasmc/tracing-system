package ru.aasmc.tracing.testinfra;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;

/**
 * Направляет приложение на OIDC-издателя на базе WireMock (класс назван не {@code WireMockConfiguration}, чтобы
 * избежать конфликта с собственным классом WireMock). Предоставляет {@link TestJwtIssuer} как бин, чтобы тесты
 * могли внедрять его.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TcWireMockConfiguration {

    public static final String ISSUER_URI_PROPERTY = "spring.security.oauth2.resourceserver.jwt.issuer-uri";
    public static final String JWK_SET_URI_PROPERTY = "spring.security.oauth2.resourceserver.jwt.jwk-set-uri";

    @Bean
    TestJwtIssuer testJwtIssuer() {
        return TestJwtIssuer.instance();
    }

    @Bean
    DynamicPropertyRegistrar wireMockProperties(TestJwtIssuer issuer) {
        return registry -> {
            registry.add(ISSUER_URI_PROPERTY, issuer::issuerUri);
            registry.add(JWK_SET_URI_PROPERTY, issuer::jwkSetUri);
        };
    }
}
