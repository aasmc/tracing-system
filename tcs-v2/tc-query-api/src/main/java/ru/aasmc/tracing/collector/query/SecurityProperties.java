package ru.aasmc.tracing.collector.query;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Настройки безопасности API в {@code tcs.security}.
 *
 * @param requiredScope scope чтения, обязательный для {@code /api/**}; authority строится как {@code SCOPE_<scope>}
 * @param adminScope scope, обязательный для создания, изменения и удаления настроек
 * @param corsAllowedOrigins источники, которым разрешены кросс-доменные запросы (UI); пустой список запрещает CORS
 * @param prometheusAllowedCidrs сети (CIDR), из которых доступен {@code /actuator/prometheus}; пустой список
 *     закрывает его всем — метрики открыты только кластерной сети, поэтому сети задаёт развёртывание
 */
@ConfigurationProperties("tcs.security")
public record SecurityProperties(
        String requiredScope,
        String adminScope,
        @Nullable List<String> corsAllowedOrigins,
        @Nullable List<String> prometheusAllowedCidrs) {

    public SecurityProperties {
        if (requiredScope == null || requiredScope.isBlank()) {
            throw new IllegalArgumentException("required scope must not be blank");
        }
        if (adminScope == null || adminScope.isBlank()) {
            throw new IllegalArgumentException("admin scope must not be blank");
        }
        corsAllowedOrigins = corsAllowedOrigins == null ? List.of() : List.copyOf(corsAllowedOrigins);
        prometheusAllowedCidrs = prometheusAllowedCidrs == null ? List.of() : List.copyOf(prometheusAllowedCidrs);
    }
}
