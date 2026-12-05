package ru.aasmc.tracing.testinfra;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Поддельный OIDC-издатель на {@link TcWireMock}. Публикует документ discovery и JWKS и выпускает JWT RS256.
 * Query API требует scope {@value #SCOPE_READ} для чтения и {@value #SCOPE_ADMIN} для mutation настроек.
 *
 * <p>Токены подписываются системным временем, а не тестовыми часами, потому что Spring Security проверяет
 * {@code exp}/{@code nbf} по собственным часам.
 */
public final class TestJwtIssuer {

    public static final String REALM_PATH = "/realms/tcs";
    public static final String JWKS_PATH = REALM_PATH + "/protocol/openid-connect/certs";
    public static final String DISCOVERY_PATH = REALM_PATH + "/.well-known/openid-configuration";
    public static final String SCOPE_READ = "tcs.read";
    public static final String SCOPE_ADMIN = "tcs.admin";

    private final RSAKey signingKey;
    private final RSAKey unknownKey;
    private final String issuer;

    private TestJwtIssuer(WireMockServer server) {
        this.signingKey = generateKey("tc-test-key");
        this.unknownKey = generateKey("unknown-key");
        this.issuer = server.baseUrl() + REALM_PATH;
        publish(server);
    }

    /** Издатель на всю JVM; стабы (пере)публикуются при первом обращении. */
    public static TestJwtIssuer instance() {
        return Holder.INSTANCE;
    }

    public String issuerUri() {
        return issuer;
    }

    public String jwkSetUri() {
        return TcWireMock.baseUrl() + JWKS_PATH;
    }

    /** Начинает токен для {@code subject}, действительный 5 минут, выпущенный этим издателем, без scope, кроме {@code openid}. */
    public TokenBuilder token(String subject) {
        return new TokenBuilder(subject);
    }

    /** Токен со scope {@value #SCOPE_READ}. */
    public String reader() {
        return token("reader").scopes(SCOPE_READ).mint();
    }

    /** Токен администратора с read и admin scope. */
    public String admin() {
        return token("admin").scopes(SCOPE_READ, SCOPE_ADMIN).mint();
    }

    private void publish(WireMockServer server) {
        String jwks = new JWKSet(signingKey.toPublicJWK()).toString();
        server.stubFor(get(urlPathEqualTo(JWKS_PATH)).willReturn(okJson(jwks)));
        String discovery = """
                {
                  "issuer": "%s",
                  "jwks_uri": "%s",
                  "authorization_endpoint": "%s/protocol/openid-connect/auth",
                  "token_endpoint": "%s/protocol/openid-connect/token",
                  "response_types_supported": ["code"],
                  "subject_types_supported": ["public"],
                  "id_token_signing_alg_values_supported": ["RS256"]
                }
                """.formatted(issuer, server.baseUrl() + JWKS_PATH, issuer, issuer);
        server.stubFor(get(urlPathEqualTo(DISCOVERY_PATH)).willReturn(okJson(discovery)));
    }

    private static RSAKey generateKey(String keyId) {
        try {
            return new RSAKeyGenerator(2048).keyID(keyId).generate();
        } catch (JOSEException e) {
            throw new IllegalStateException("Cannot generate RSA key", e);
        }
    }

    /** Плавный построитель JWT; каждый метод возвращает этот построитель. */
    public final class TokenBuilder {

        private final String subject;
        private final List<String> scopes = new ArrayList<>();
        private Instant issuedAt = Instant.now();
        private Duration lifetime = Duration.ofMinutes(5);
        private String tokenIssuer = issuer;
        private RSAKey key = signingKey;

        private TokenBuilder(String subject) {
            this.subject = Objects.requireNonNull(subject, "subject");
        }

        public TokenBuilder scopes(String... values) {
            scopes.addAll(List.of(values));
            return this;
        }

        public TokenBuilder lifetime(Duration value) {
            this.lifetime = Objects.requireNonNull(value, "value");
            return this;
        }

        /** Выпущен 1 час назад, истёк 55 минут назад. */
        public TokenBuilder expired() {
            this.issuedAt = Instant.now().minus(Duration.ofHours(1));
            this.lifetime = Duration.ofMinutes(5);
            return this;
        }

        /** Подписан опубликованным ключом, но несёт другой {@code iss}. */
        public TokenBuilder wrongIssuer() {
            this.tokenIssuer = "https://other-idp.example/realms/other";
            return this;
        }

        /** Подписан ключом, которого нет в JWKS. */
        public TokenBuilder unknownKey() {
            this.key = unknownKey;
            return this;
        }

        public String mint() {
            List<String> allScopes = new ArrayList<>();
            allScopes.add("openid");
            allScopes.addAll(scopes);
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .issuer(tokenIssuer)
                    .subject(subject)
                    .audience("tcs-api")
                    .jwtID(UUID.randomUUID().toString())
                    .issueTime(Date.from(issuedAt))
                    .notBeforeTime(Date.from(issuedAt))
                    .expirationTime(Date.from(issuedAt.plus(lifetime)))
                    .claim("preferred_username", subject)
                    .claim("scope", String.join(" ", allScopes))
                    .build();
            JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.RS256)
                    .keyID(key.getKeyID())
                    .type(JOSEObjectType.JWT)
                    .build();
            SignedJWT jwt = new SignedJWT(header, claims);
            try {
                jwt.sign(new RSASSASigner(key));
            } catch (JOSEException e) {
                throw new IllegalStateException("Cannot sign JWT", e);
            }
            return jwt.serialize();
        }
    }

    private static final class Holder {
        static final TestJwtIssuer INSTANCE = new TestJwtIssuer(TcWireMock.server());
    }
}
