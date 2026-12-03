package ru.aasmc.tracing.collector.query;

import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;

/** Мелкие помощники HTTP-тестов модуля. */
final class HttpTestSupport {

    private HttpTestSupport() {}

    /** Запрос с Bearer-токеном. */
    static HttpEntity<Void> bearer(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return new HttpEntity<>(headers);
    }
}
