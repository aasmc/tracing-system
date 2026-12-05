package ru.aasmc.opentelemetrydemo.idp;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

@Configuration(proxyBeanMethods = false)
class IdpDownstreamConfiguration {

    @Bean
    AccountClient accountClient(RestClient.Builder builder, IdpDownstreamProperties properties) {
        return new AccountClient(DownstreamHttp.restClient(builder, properties.account()));
    }

    @Bean
    AuditClient auditClient(RestClient.Builder builder, IdpDownstreamProperties properties) {
        return new AuditClient(DownstreamHttp.restClient(builder, properties.audit()));
    }
}
