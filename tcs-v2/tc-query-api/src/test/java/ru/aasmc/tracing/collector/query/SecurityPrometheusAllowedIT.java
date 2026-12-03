package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Prometheus доступен без токена из настроенных сетей — здесь в список входит localhost,
 * поэтому запрос с самого хоста успешен.
 */
@QueryApiIT(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "tcs.security.prometheus-allowed-cidrs[0]=127.0.0.0/8",
            "tcs.security.prometheus-allowed-cidrs[1]=::1/128"
        })
@AutoConfigureTestRestTemplate
class SecurityPrometheusAllowedIT {

    private final TestRestTemplate rest;

    SecurityPrometheusAllowedIT(TestRestTemplate rest) {
        this.rest = rest;
    }

    @Test
    @DisplayName("prometheus открыт для адресов из настроенных сетей без токена")
    void given_localCidr_when_prometheusCalled_then_ok() {
        ResponseEntity<String> response = rest.getForEntity("/actuator/prometheus", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("jvm_");
    }
}
