package ru.aasmc.tracing.testinfra;

import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;

import com.github.tomakehurst.wiremock.WireMockServer;

/**
 * Сервер WireMock на всю JVM для единственной внешней HTTP-точки TCS: OIDC-издателя (документ discovery и JWKS,
 * {@link TestJwtIssuer}). Больше ничто не мокается.
 *
 * <p>Использует shaded-артефакт {@code wiremock-standalone}, чтобы Jetty и Jackson 2 от WireMock не конфликтовали
 * с версиями Jetty 12 / Jackson 3, управляемыми Spring Boot 4.
 */
public final class TcWireMock {

    private TcWireMock() {}

    public static WireMockServer server() {
        return Holder.INSTANCE;
    }

    public static String baseUrl() {
        return server().baseUrl();
    }

    private static final class Holder {
        static final WireMockServer INSTANCE = start();

        private static WireMockServer start() {
            WireMockServer server = new WireMockServer(options().dynamicPort());
            server.start();
            Runtime.getRuntime().addShutdownHook(new Thread(server::stop, "tc-wiremock-stop"));
            return server;
        }
    }
}
