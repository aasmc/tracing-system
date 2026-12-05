package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.SupplierJwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import ru.aasmc.tracing.testinfra.TestJwtIssuer;

/**
 * Безопасность API через боевой путь авто-конфигурации: {@code issuer-uri} задан ранним
 * {@code @DynamicPropertySource}, поэтому декодер создаёт автоконфигурация Spring Boot и сама выполняет
 * discovery и проверку подписи/издателя/срока по JWKS WireMock-издателя. Дальше — 401/403/200, открытые
 * health и OpenAPI, CORS и ограничение prometheus по сетям (здесь localhost вне списка — доступ закрыт).
 */
@QueryApiIT(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "tcs.security.cors-allowed-origins[0]=https://ui.example",
            "tcs.security.prometheus-allowed-cidrs[0]=10.0.0.0/8"
        })
@AutoConfigureTestRestTemplate
class SecurityIT {

    private final TestRestTemplate rest;
    private final TestJwtIssuer issuer;
    private final JwtDecoder decoder;

    SecurityIT(TestRestTemplate rest, TestJwtIssuer issuer, JwtDecoder decoder) {
        this.rest = rest;
        this.issuer = issuer;
        this.decoder = decoder;
    }

    @DynamicPropertySource
    static void issuerProperties(DynamicPropertyRegistry registry) {
        // ранняя регистрация: условие авто-конфигурации декодера видит свойство до старта контекста
        registry.add(
                "spring.security.oauth2.resourceserver.jwt.issuer-uri",
                () -> TestJwtIssuer.instance().issuerUri());
    }

    @Test
    @DisplayName("декодер создан боевой авто-конфигурацией по issuer-uri")
    void given_issuerUriProperty_when_contextStarted_then_bootDecoderUsed() {
        assertThat(decoder).isInstanceOf(SupplierJwtDecoder.class);
    }

    @Test
    @DisplayName("токен со scope открывает API, без токена и с испорченными токенами — 401, без scope — 403")
    void given_variousTokens_when_called_then_statuses() {
        assertThat(get("/api/v2/attribute-keys", HttpTestSupport.bearer(issuer.reader()))
                        .getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(get("/api/v2/attribute-keys", null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(get("/api/v2/attribute-keys", HttpTestSupport.bearer("not-a-jwt"))
                        .getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(get(
                                "/api/v2/attribute-keys",
                                HttpTestSupport.bearer(issuer.token("late")
                                        .scopes(TestJwtIssuer.SCOPE_READ)
                                        .expired()
                                        .mint()))
                        .getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(get(
                                "/api/v2/attribute-keys",
                                HttpTestSupport.bearer(issuer.token("stranger")
                                        .scopes(TestJwtIssuer.SCOPE_READ)
                                        .wrongIssuer()
                                        .mint()))
                        .getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(get(
                                "/api/v2/attribute-keys",
                                HttpTestSupport.bearer(issuer.token("alien")
                                        .scopes(TestJwtIssuer.SCOPE_READ)
                                        .unknownKey()
                                        .mint()))
                        .getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(get(
                                "/api/v2/attribute-keys",
                                HttpTestSupport.bearer(issuer.token("nobody").mint()))
                        .getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    @DisplayName("health и документ OpenAPI открыты без токена")
    void given_noToken_when_publicEndpointsCalled_then_ok() {
        assertThat(rest.getForEntity("/actuator/health", String.class).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(rest.getForEntity("/v3/api-docs", String.class).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(rest.getForEntity("/v3/api-docs.yaml", String.class).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    @Test
    @DisplayName("CORS разрешает настроенный источник и отклоняет запрос с чужим")
    void given_corsOrigin_when_called_then_headerOnlyForAllowed() {
        HttpHeaders allowedHeaders = new HttpHeaders();
        allowedHeaders.setBearerAuth(issuer.reader());
        allowedHeaders.setOrigin("https://ui.example");
        ResponseEntity<String> allowed = get("/api/v2/attribute-keys", new HttpEntity<>(allowedHeaders));
        assertThat(allowed.getStatusCode())
                .as("тело ответа: %s", allowed.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(allowed.getHeaders().getFirst("Access-Control-Allow-Origin")).isEqualTo("https://ui.example");

        HttpHeaders foreignHeaders = new HttpHeaders();
        foreignHeaders.setBearerAuth(issuer.reader());
        foreignHeaders.setOrigin("https://evil.example");
        // запрос с неразрешённым источником отклоняется фильтром CORS целиком
        ResponseEntity<String> foreign = get("/api/v2/attribute-keys", new HttpEntity<>(foreignHeaders));
        assertThat(foreign.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(foreign.getHeaders().getFirst("Access-Control-Allow-Origin")).isNull();
    }

    @Test
    @DisplayName("preflight разрешает все методы CRUD с настроенного источника и отклоняет чужой источник")
    void given_preflightFromAllowedOrigin_when_optionsCalled_then_crudMethodsAllowed() {
        for (HttpMethod method : List.of(HttpMethod.GET, HttpMethod.POST, HttpMethod.PUT, HttpMethod.DELETE)) {
            HttpHeaders headers = new HttpHeaders();
            headers.setOrigin("https://ui.example");
            headers.setAccessControlRequestMethod(method);

            ResponseEntity<String> response =
                    rest.exchange("/api/v2/traces", HttpMethod.OPTIONS, new HttpEntity<>(headers), String.class);

            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(response.getHeaders().getFirst("Access-Control-Allow-Origin"))
                    .isEqualTo("https://ui.example");
            assertThat(response.getHeaders().getFirst("Access-Control-Allow-Methods"))
                    .contains(method.name());
        }

        HttpHeaders foreign = new HttpHeaders();
        foreign.setOrigin("https://evil.example");
        foreign.setAccessControlRequestMethod(HttpMethod.POST);
        ResponseEntity<String> rejected =
                rest.exchange("/api/v2/traces", HttpMethod.OPTIONS, new HttpEntity<>(foreign), String.class);
        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(rejected.getHeaders().getFirst("Access-Control-Allow-Origin"))
                .isNull();
    }

    @Test
    @DisplayName("предупреждение об обрезанном поиске открыто кросс-доменному клиенту")
    void given_crossOriginClampedSearch_when_called_then_warningExposed() {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(issuer.reader());
        headers.setOrigin("https://ui.example");

        ResponseEntity<String> response = get(
                "/api/v2/traces?attr.a=1&from=2020-01-01T00:00:00Z&to=2037-01-01T00:00:00Z", new HttpEntity<>(headers));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().get("Warning"))
                .isNotNull()
                .anySatisfy(warning -> assertThat(warning).contains("clamped"));
        assertThat(response.getHeaders().getFirst("Access-Control-Expose-Headers"))
                .contains("Warning");
    }

    @Test
    @DisplayName("prometheus закрыт для адресов вне настроенных сетей")
    void given_foreignCidr_when_prometheusCalled_then_denied() {
        // localhost не входит в 10.0.0.0/8: аноним получает 401, аутентифицированный — 403
        assertThat(rest.getForEntity("/actuator/prometheus", String.class).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(get("/actuator/prometheus", HttpTestSupport.bearer(issuer.reader()))
                        .getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    private ResponseEntity<String> get(String path, @Nullable HttpEntity<Void> entity) {
        return rest.exchange(
                path, HttpMethod.GET, entity == null ? new HttpEntity<>(new HttpHeaders()) : entity, String.class);
    }
}
