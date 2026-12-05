package ru.aasmc.opentelemetrydemo.idp;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("idp.downstream")
public record IdpDownstreamProperties(
        @Valid HttpClient account, @Valid HttpClient audit) {

    public IdpDownstreamProperties {
        Objects.requireNonNull(account, "account client properties are required");
        Objects.requireNonNull(audit, "audit client properties are required");
    }

    public record HttpClient(
            @NotNull URI baseUrl,
            @NotNull Duration connectTimeout,
            @NotNull Duration readTimeout) {
        public HttpClient {
            Objects.requireNonNull(baseUrl, "baseUrl is required");
            Objects.requireNonNull(connectTimeout, "connectTimeout is required");
            Objects.requireNonNull(readTimeout, "readTimeout is required");
            if (!baseUrl.isAbsolute()) {
                throw new IllegalArgumentException("baseUrl must be absolute");
            }
            if (connectTimeout.isZero() || connectTimeout.isNegative()) {
                throw new IllegalArgumentException("connectTimeout must be positive");
            }
            if (readTimeout.isZero() || readTimeout.isNegative()) {
                throw new IllegalArgumentException("readTimeout must be positive");
            }
        }
    }
}
