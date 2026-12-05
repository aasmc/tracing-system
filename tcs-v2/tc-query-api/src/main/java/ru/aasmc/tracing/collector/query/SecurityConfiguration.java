package ru.aasmc.tracing.collector.query;

import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * Безопасность API: JWT resource server, чтение {@code /api/**} требует scope из
 * {@code tcs.security.required-scope}, mutation настроек — {@code tcs.security.admin-scope}, health открыт,
 * {@code /actuator/prometheus} доступен только из настроенных сетей, документ OpenAPI открыт (его читает генератор
 * клиента UI). Сессий нет: API не хранит состояния, а CSRF не нужен без cookie-аутентификации.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
class SecurityConfiguration {

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, SecurityProperties properties) throws Exception {
        http.csrf(csrf -> csrf.disable());
        http.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
        http.authorizeHttpRequests(authorize -> authorize
                .requestMatchers("/actuator/health/**")
                .permitAll()
                .requestMatchers("/actuator/prometheus")
                .access(prometheusNetworks(properties.prometheusAllowedCidrs()))
                .requestMatchers("/v3/api-docs", "/v3/api-docs.yaml", "/v3/api-docs/**")
                .permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v2/analytics/widgets", "/api/v2/important-rules")
                .hasAuthority("SCOPE_" + properties.adminScope())
                .requestMatchers(HttpMethod.PUT, "/api/v2/analytics/widgets/*", "/api/v2/important-rules/*")
                .hasAuthority("SCOPE_" + properties.adminScope())
                .requestMatchers(HttpMethod.DELETE, "/api/v2/analytics/widgets/*", "/api/v2/important-rules/*")
                .hasAuthority("SCOPE_" + properties.adminScope())
                .requestMatchers("/api/**")
                .hasAuthority("SCOPE_" + properties.requiredScope())
                .anyRequest()
                .denyAll());
        http.oauth2ResourceServer(oauth2 -> oauth2.jwt(Customizer.withDefaults()));
        http.cors(Customizer.withDefaults());
        return http.build();
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource(SecurityProperties properties) {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(properties.corsAllowedOrigins());
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE"));
        configuration.setAllowedHeaders(List.of("Authorization", "Content-Type"));
        // кросс-доменный клиент читает предупреждения о послаблениях поиска
        configuration.addExposedHeader("Warning");
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", configuration);
        return source;
    }

    /** Пускает только адреса из настроенных сетей; пустой список запрещает доступ всем. */
    private static AuthorizationManager<RequestAuthorizationContext> prometheusNetworks(List<String> cidrs) {
        List<IpAddressMatcher> matchers =
                cidrs.stream().map(IpAddressMatcher::new).toList();
        return (authentication, context) -> {
            String address = context.getRequest().getRemoteAddr();
            boolean allowed = matchers.stream().anyMatch(matcher -> matcher.matches(address));
            return new AuthorizationDecision(allowed);
        };
    }
}
