package ru.aasmc.tracing.collector.opensearch;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import javax.net.ssl.SSLContext;
import org.apache.hc.client5.http.auth.AuthScope;
import org.apache.hc.client5.http.auth.UsernamePasswordCredentials;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.impl.auth.BasicCredentialsProvider;
import org.apache.hc.client5.http.impl.nio.PoolingAsyncClientConnectionManagerBuilder;
import org.apache.hc.client5.http.ssl.ClientTlsStrategyBuilder;
import org.apache.hc.client5.http.ssl.DefaultHostnameVerifier;
import org.apache.hc.client5.http.ssl.HostnameVerificationPolicy;
import org.apache.hc.client5.http.ssl.NoopHostnameVerifier;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.nio.ssl.TlsStrategy;
import org.apache.hc.core5.ssl.SSLContextBuilder;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.opensearch.client.json.jackson3.JacksonJsonpMapper;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.transport.OpenSearchTransport;
import org.opensearch.client.transport.httpclient5.ApacheHttpClient5TransportBuilder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Регистрирует единственный комплект client/transport для приложения без автоматического выбора устаревшего
 * транспорта и без Spring Data repositories. Конфигурация импортируется явно, использует только Jackson 3 и не
 * создаёт DataSource или transaction manager. Transport разделяется всеми вызовами и закрывается Spring при
 * остановке контекста; client не требует отдельного закрытия.
 *
 * <p>Регистрация откладывается до явного tcs.opensearch.uris. Без него существующее JDBC-приложение не обязано
 * иметь работающий OpenSearch, а client, transport и health indicator вообще не создаются. Явно заданные URI,
 * credentials и TLS-материал проходят прежнюю строгую валидацию без локальных секретов или trust-all.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "tcs.opensearch", name = "uris")
@EnableConfigurationProperties(OpenSearchProperties.class)
public class OpenSearchClientConfiguration {

    /**
     * Создаёт Apache transport с заранее вычисленной TLS-стратегией и ограниченным пулом. Jackson mapper настроен
     * без FAIL_ON_TRAILING_TOKENS, как того требует используемый клиент. Basic credentials регистрируются только в
     * защищённом режиме: в insecure HTTP-режиме отсутствие секретов является допустимым и не приводит к обращению
     * к пустому паролю. Общий лимит, лимит на узел и TTL применяются к каждому реальному соединению пула.
     *
     * <p>TLS-стратегия вычисляется до регистрации callback, поскольку checked exceptions загрузки хранилища не
     * должны теряться внутри callback. Spring закроет transport через {@link OpenSearchTransport#close()}.
     *
     * @param properties проверенные адреса, секреты, TLS-материал, таймауты и границы пула
     * @return настроенный transport, готовый к реальным вызовам и закрытию средствами Spring
     * @throws GeneralSecurityException если тип trustStore, ключи или SSLContext не могут быть созданы
     * @throws IOException если trustStore невозможно прочитать
     * @throws IllegalArgumentException если URI не может быть преобразован в адрес узла
     */
    @Bean(destroyMethod = "close")
    OpenSearchTransport openSearchTransport(OpenSearchProperties properties)
            throws GeneralSecurityException, IOException {
        HttpHost[] hosts = properties.uris().stream()
                .map(uri -> HttpHost.create(URI.create(uri)))
                .toArray(HttpHost[]::new);
        ApacheHttpClient5TransportBuilder builder = ApacheHttpClient5TransportBuilder.builder(hosts)
                .setMapper(new JacksonJsonpMapper(JsonMapper.builder()
                        .disable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .build()))
                .setConnectionConfigCallback(
                        connection -> connection.setConnectTimeout(Timeout.of(properties.connectTimeout())))
                .setRequestConfigCallback(request -> request.setConnectionRequestTimeout(
                                Timeout.of(properties.connectionRequestTimeout()))
                        .setResponseTimeout(Timeout.of(properties.socketTimeout())));
        TlsStrategy tlsStrategy =
                properties.uris().stream().anyMatch(uri -> uri.startsWith("https://")) ? tlsStrategy(properties) : null;
        builder.setHttpClientConfigCallback(httpClient -> {
            if (!properties.insecure()) {
                BasicCredentialsProvider credentials = new BasicCredentialsProvider();
                for (HttpHost host : hosts) {
                    credentials.setCredentials(
                            new AuthScope(host),
                            new UsernamePasswordCredentials(
                                    properties.username(), properties.password().toCharArray()));
                }
                httpClient.setDefaultCredentialsProvider(credentials);
            }
            PoolingAsyncClientConnectionManagerBuilder pool = PoolingAsyncClientConnectionManagerBuilder.create()
                    .setMaxConnTotal(properties.maxConnections())
                    .setMaxConnPerRoute(properties.maxConnectionsPerRoute())
                    .setConnectionConfigResolver(route -> ConnectionConfig.custom()
                            .setTimeToLive(TimeValue.of(properties.connectionTimeToLive()))
                            .build());
            if (tlsStrategy != null) {
                pool.setTlsStrategy(tlsStrategy);
            }
            return httpClient.setConnectionManager(pool.build());
        });
        return builder.build();
    }

    /**
     * Создаёт client поверх разделяемого transport, не открывая дополнительных соединений.
     *
     * @param transport transport с управляемым Spring жизненным циклом
     * @return единственный client приложения для синхронных вызовов OpenSearch
     */
    @Bean
    OpenSearchClient openSearchClient(OpenSearchTransport transport) {
        return new OpenSearchClient(transport);
    }

    /**
     * Создаёт health check, который выполняет настоящий info-запрос и сообщает версию узла. Ошибки транспорта и
     * ответа не выбрасываются наружу, а преобразуются в DOWN с исходной причиной.
     *
     * @param client client, разделяющий transport приложения
     * @return индикатор состояния OpenSearch с detail {@code version} при успешном ответе
     */
    @Bean
    HealthIndicator openSearchHealthIndicator(OpenSearchClient client) {
        return () -> {
            try {
                String version = client.info().version().number();
                return Health.up().withDetail("version", version).build();
            } catch (IOException | RuntimeException exception) {
                return Health.down(exception).build();
            }
        };
    }

    /**
     * Загружает только явно доверенные сертификаты и выбирает verifier через CLIENT-политику Apache. Это не даёт
     * встроенной JDK-проверке переопределить выбранную настройку hostname verification; при включённой проверке
     * используется строгий verifier, при выключенной — verifier, пропускающий несовпадение имени. Доверие к
     * сертификату по-прежнему определяется trustStore, а не отключается.
     *
     * @param properties путь, тип и пароль trustStore, а также настройка проверки имени хоста
     * @return асинхронная TLS-стратегия для общего connection manager
     * @throws GeneralSecurityException если хранилище или SSLContext не могут быть инициализированы
     * @throws IOException если файл trustStore недоступен или повреждён
     */
    private static TlsStrategy tlsStrategy(OpenSearchProperties properties)
            throws GeneralSecurityException, IOException {
        KeyStore trustStore = KeyStore.getInstance(properties.trustStoreType());
        Path path = Path.of(properties.trustStore());
        try (InputStream input = Files.newInputStream(path)) {
            trustStore.load(input, properties.trustStorePassword().toCharArray());
        }
        SSLContext sslContext =
                SSLContextBuilder.create().loadTrustMaterial(trustStore, null).build();
        return ClientTlsStrategyBuilder.create()
                .setSslContext(sslContext)
                .setHostVerificationPolicy(HostnameVerificationPolicy.CLIENT)
                .setHostnameVerifier(
                        properties.hostnameVerification()
                                ? new DefaultHostnameVerifier()
                                : NoopHostnameVerifier.INSTANCE)
                .buildAsync();
    }
}
