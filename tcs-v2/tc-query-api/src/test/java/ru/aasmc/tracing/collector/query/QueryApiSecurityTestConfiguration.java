package ru.aasmc.tracing.collector.query;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoders;
import ru.aasmc.tracing.testinfra.TestJwtIssuer;

/**
 * Декодер JWT для тестов: настоящий, против WireMock-издателя — с discovery, проверкой подписи по JWKS,
 * издателя и срока действия. Бин объявлен явно, потому что авто-конфигурация создаёт декодер по свойству
 * {@code issuer-uri}, а динамические тестовые свойства регистрируются после оценки условий авто-конфигурации
 * и потому на неё не влияют. Когда тест задаёт {@code issuer-uri} сам (ранним {@code @DynamicPropertySource}),
 * этот бин уступает дорогу боевому пути авто-конфигурации.
 */
@TestConfiguration(proxyBeanMethods = false)
class QueryApiSecurityTestConfiguration {

    @Bean
    @ConditionalOnExpression("''.equals('${spring.security.oauth2.resourceserver.jwt.issuer-uri:}')")
    JwtDecoder jwtDecoder(TestJwtIssuer issuer) {
        return JwtDecoders.fromIssuerLocation(issuer.issuerUri());
    }
}
