package ru.aasmc.tracing.collector.opensearch;

import java.time.Duration;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Проверенные параметры подключения к OpenSearch. Экземпляр создаётся при связывании конфигурации и затем неизменен:
 * пустые обязательные значения, небезопасные сочетания и нарушенные ограничения пула отклоняются до создания
 * транспорта. Секреты не включаются в строковое представление.
 *
 * @param uris непустой список адресов узлов без учётных данных в URI; список копируется защитно
 * @param username имя пользователя из внешнего секрета; обязательно, если {@code insecure=false}
 * @param password пароль из внешнего секрета; обязателен, если {@code insecure=false}
 * @param insecure разрешает HTTP без Basic credentials только для тестовых контейнеров; по умолчанию {@code false},
 *                 а значение {@code true} несовместимо с HTTPS
 * @param trustStore путь к хранилищу доверенных сертификатов; обязателен для HTTPS и не используется для HTTP
 * @param trustStorePassword пароль хранилища доверенных сертификатов; обязателен для HTTPS
 * @param trustStoreType тип хранилища, например {@code JKS} или {@code PKCS12}; по умолчанию {@code JKS}
 * @param hostnameVerification проверять имя хоста в сертификате; по умолчанию {@code true}. Отключение не заменяет
 *                             trustStore и не включает доверие ко всем сертификатам
 * @param connectTimeout предельное время установления TCP/TLS-соединения; по умолчанию одна секунда
 * @param connectionRequestTimeout предельное время ожидания соединения из пула; по умолчанию одна секунда
 * @param socketTimeout предельное время ожидания ответа сервера; по умолчанию 30 секунд
 * @param maxConnections общий положительный предел соединений пула; по умолчанию 30
 * @param maxConnectionsPerRoute положительный предел соединений на узел, не превышающий общий; по умолчанию 10
 * @param connectionTimeToLive положительный предел времени жизни соединения в пуле; по умолчанию 30 секунд
 * @throws IllegalArgumentException если отсутствуют обязательные URI, credentials или TLS-материал, URI содержит
 *                                  userinfo, таймаут неположителен либо нарушены ограничения пула
 */
@ConfigurationProperties("tcs.opensearch")
public record OpenSearchProperties(
        List<String> uris,
        @Nullable String username,
        @Nullable String password,
        @Nullable Boolean insecure,
        @Nullable String trustStore,
        @Nullable String trustStorePassword,
        @Nullable String trustStoreType,
        @Nullable Boolean hostnameVerification,
        @Nullable Duration connectTimeout,
        @Nullable Duration connectionRequestTimeout,
        @Nullable Duration socketTimeout,
        @Nullable Integer maxConnections,
        @Nullable Integer maxConnectionsPerRoute,
        @Nullable Duration connectionTimeToLive) {

    public OpenSearchProperties {
        uris = uris == null ? List.of() : List.copyOf(uris);
        if (uris.isEmpty()) {
            throw new IllegalArgumentException("tcs.opensearch.uris must contain at least one OpenSearch URI");
        }
        for (String uri : uris) {
            if (uri == null || uri.isBlank()) {
                throw new IllegalArgumentException("tcs.opensearch.uris must not contain blank URIs");
            }
            if (uri.contains("@")) {
                throw new IllegalArgumentException(
                        "Credentials must be supplied through tcs.opensearch credentials, not URI userinfo");
            }
        }
        if (insecure == null) {
            insecure = false;
        }
        if (hostnameVerification == null) {
            hostnameVerification = true;
        }
        if (trustStoreType == null || trustStoreType.isBlank()) {
            trustStoreType = "JKS";
        }
        if (connectTimeout == null) {
            connectTimeout = Duration.ofSeconds(1);
        }
        if (connectionRequestTimeout == null) {
            connectionRequestTimeout = Duration.ofSeconds(1);
        }
        if (socketTimeout == null) {
            socketTimeout = Duration.ofSeconds(30);
        }
        if (maxConnections == null) {
            maxConnections = 30;
        }
        if (maxConnectionsPerRoute == null) {
            maxConnectionsPerRoute = 10;
        }
        if (connectionTimeToLive == null) {
            connectionTimeToLive = Duration.ofSeconds(30);
        }
        if (maxConnections <= 0 || maxConnectionsPerRoute <= 0 || maxConnectionsPerRoute > maxConnections) {
            throw new IllegalArgumentException("OpenSearch connection pool bounds are invalid");
        }
        if (connectTimeout.isNegative()
                || connectTimeout.isZero()
                || connectionRequestTimeout.isNegative()
                || connectionRequestTimeout.isZero()
                || socketTimeout.isNegative()
                || socketTimeout.isZero()
                || connectionTimeToLive.isNegative()
                || connectionTimeToLive.isZero()) {
            throw new IllegalArgumentException("OpenSearch timeouts must be positive");
        }
        if (!insecure && (username == null || username.isBlank() || password == null || password.isBlank())) {
            throw new IllegalArgumentException(
                    "tcs.opensearch.username and password are required outside insecure test mode");
        }
        for (String uri : uris) {
            if (uri.startsWith("https://")) {
                if (insecure) {
                    throw new IllegalArgumentException("insecure test mode supports only http:// URIs");
                }
                if (trustStore == null
                        || trustStore.isBlank()
                        || trustStorePassword == null
                        || trustStorePassword.isBlank()) {
                    throw new IllegalArgumentException("trustStore and trustStorePassword are required for HTTPS");
                }
            }
        }
    }

    /**
     * Возвращает диагностическое представление без username, password и пароля trustStore.
     *
     * @return параметры, безопасные для журналирования конфигурации
     */
    @Override
    public String toString() {
        return "OpenSearchProperties[uris=" + uris + ", insecure=" + insecure + ", hostnameVerification="
                + hostnameVerification + ", maxConnections=" + maxConnections + ", maxConnectionsPerRoute="
                + maxConnectionsPerRoute + ", connectionTimeToLive=" + connectionTimeToLive + "]";
    }
}
