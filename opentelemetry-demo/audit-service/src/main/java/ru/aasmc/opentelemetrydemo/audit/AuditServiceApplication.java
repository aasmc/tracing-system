package ru.aasmc.opentelemetrydemo.audit;

import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.TextMapPropagator;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class AuditServiceApplication {

    @Bean
    TextMapPropagator textMapPropagator() {
        return W3CTraceContextPropagator.getInstance();
    }

    public static void main(String[] args) {
        SpringApplication.run(AuditServiceApplication.class, args);
    }
}
