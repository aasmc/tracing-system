package ru.aasmc.opentelemetrydemo.idp;

import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.TextMapPropagator;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
@ConfigurationPropertiesScan
public class IdpServiceApplication {

    @Bean
    TextMapPropagator textMapPropagator() {
        return W3CTraceContextPropagator.getInstance();
    }

    public static void main(String[] args) {
        SpringApplication.run(IdpServiceApplication.class, args);
    }
}
