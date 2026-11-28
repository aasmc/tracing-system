package ru.aasmc.tracing.starter;

import java.util.ArrayList;
import java.util.List;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.aop.support.ComposablePointcut;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.annotation.AnnotationMatchingPointcut;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Role;
import org.springframework.core.env.Environment;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.util.function.SingletonSupplier;

/**
 * Registers {@link KafkaSpanExporter} as a span exporter, which Spring Boot's batch span processor then feeds, and
 * applies {@link TraceAttribute} annotations. Every bean backs off when the application defines its own.
 */
@AutoConfiguration
@EnableConfigurationProperties(OtlpKafkaTracingProperties.class)
public class OtlpKafkaTracingAutoConfiguration {

    /** Micrometer Tracing copies these baggage entries onto every span, so their keys are searchable too. */
    private static final String BAGGAGE_TAG_FIELDS_PROPERTY = "management.tracing.baggage.tag-fields";

    @Bean
    @ConditionalOnMissingBean
    public SearchableAttributeKeys searchableAttributeKeys(
            OtlpKafkaTracingProperties properties, Environment environment) {
        List<String> keys = new ArrayList<>(properties.getSearchableAttributeKeys());
        keys.addAll(Binder.get(environment)
                .bind(BAGGAGE_TAG_FIELDS_PROPERTY, Bindable.listOf(String.class))
                .orElse(List.of()));
        return new SearchableAttributeKeys(keys);
    }

    /**
     * The producer is deliberately not a bean: as a bean, Spring would stop it with the other lifecycle beans, before
     * the tracer provider has exported its last spans. The exporter closes it on shutdown instead.
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBooleanProperty(name = "tcs.tracing.enabled", matchIfMissing = true)
    public KafkaSpanExporter kafkaSpanExporter(
            OtlpKafkaTracingProperties properties, SearchableAttributeKeys searchableAttributeKeys) {
        DefaultKafkaProducerFactory<String, byte[]> producerFactory = new DefaultKafkaProducerFactory<>(
                properties.getKafka().buildProducerProperties(), new StringSerializer(), new ByteArraySerializer());
        return new KafkaSpanExporter(
                new KafkaTemplate<>(producerFactory), properties.getTopic(), searchableAttributeKeys);
    }

    /**
     * Matches methods annotated with {@link TraceAttribute} or {@link TraceAttributes}, also when the annotation is
     * declared on an interface or superclass method. Infrastructure role, so the advisor is applied by whichever
     * auto-proxy creator Spring Boot registers, including the one used when AspectJ is not on the classpath. Static,
     * because advisors are created before ordinary beans; the key registry is therefore looked up on first use.
     */
    @Bean
    @ConditionalOnMissingBean(name = "traceAttributeAdvisor")
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    public static DefaultPointcutAdvisor traceAttributeAdvisor(
            ObjectProvider<SearchableAttributeKeys> searchableAttributeKeys) {
        ComposablePointcut pointcut = new ComposablePointcut(
                        new AnnotationMatchingPointcut(null, TraceAttribute.class, true))
                .union(new AnnotationMatchingPointcut(null, TraceAttributes.class, true));
        return new DefaultPointcutAdvisor(
                pointcut, new TraceAttributeInterceptor(SingletonSupplier.of(searchableAttributeKeys::getObject)));
    }
}
