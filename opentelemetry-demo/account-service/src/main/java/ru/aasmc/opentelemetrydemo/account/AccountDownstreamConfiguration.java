package ru.aasmc.opentelemetrydemo.account;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

@Configuration(proxyBeanMethods = false)
class AccountDownstreamConfiguration {

    @Bean
    AuditClient auditClient(RestClient.Builder builder, AccountDownstreamProperties properties) {
        return new AuditClient(DownstreamHttp.restClient(builder, properties.audit()));
    }
}
