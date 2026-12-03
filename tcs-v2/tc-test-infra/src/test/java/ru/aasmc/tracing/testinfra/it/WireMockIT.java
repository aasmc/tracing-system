package ru.aasmc.tracing.testinfra.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoders;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import ru.aasmc.tracing.testinfra.TcWireMockConfiguration;
import ru.aasmc.tracing.testinfra.TestJwtIssuer;

@InfraIT
class WireMockIT {

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private final TestJwtIssuer issuer;
    private final Environment environment;

    WireMockIT(TestJwtIssuer issuer, Environment environment) {
        this.issuer = issuer;
        this.environment = environment;
    }

    @Test
    @DisplayName("OIDC discovery-документ и JWKS отдаются и зарегистрированы как свойства")
    void given_issuer_when_fetchingDiscoveryAndJwks_then_served() throws Exception {
        HttpResponse<String> discovery = get(issuer.issuerUri() + "/.well-known/openid-configuration");
        HttpResponse<String> jwks = get(issuer.jwkSetUri());

        assertThat(discovery.statusCode()).isEqualTo(200);
        assertThat(discovery.body()).contains("\"issuer\": \"" + issuer.issuerUri() + "\"");
        assertThat(jwks.statusCode()).isEqualTo(200);
        assertThat(jwks.body()).contains("\"kid\":\"tc-test-key\"").doesNotContain("\"d\":");
        assertThat(environment.getProperty(TcWireMockConfiguration.ISSUER_URI_PROPERTY))
                .isEqualTo(issuer.issuerUri());
    }

    @Test
    @DisplayName("JWT от TestJwtIssuer проходит проверку декодером Nimbus, собранным по issuer'у")
    void given_mintedToken_when_decodedViaIssuerLocation_then_validWithScope() {
        JwtDecoder decoder = JwtDecoders.fromIssuerLocation(issuer.issuerUri());

        Jwt jwt = decoder.decode(issuer.reader());

        assertThat(jwt.getIssuer()).hasToString(issuer.issuerUri());
        assertThat(jwt.getClaimAsString("scope")).isEqualTo("openid tcs.read");
    }

    @Test
    @DisplayName("просроченные токены, токены с чужим issuer'ом и неизвестным ключом отклоняются")
    void given_invalidTokens_when_decoded_then_rejected() {
        JwtDecoder decoder = JwtDecoders.fromIssuerLocation(issuer.issuerUri());

        assertThatThrownBy(() -> decoder.decode(issuer.token("u").expired().mint()))
                .isInstanceOf(JwtValidationException.class)
                .hasMessageContaining("expired");
        assertThatThrownBy(() -> decoder.decode(issuer.token("u").wrongIssuer().mint()))
                .isInstanceOf(JwtValidationException.class)
                .hasMessageContaining("iss");
        assertThatThrownBy(() -> decoder.decode(issuer.token("u").unknownKey().mint()))
                .isInstanceOf(BadJwtException.class);
    }

    private static HttpResponse<String> get(String uri) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(uri)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }
}
