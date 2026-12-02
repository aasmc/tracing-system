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
 * Регистрирует {@link KafkaSpanExporter} как экспортёр спанов, который затем обслуживает пакетный процессор спанов
 * Spring Boot, и применяет аннотации {@link TraceAttribute}. Каждый бин уступает место бину, определённому
 * приложением.
 */
@AutoConfiguration
@EnableConfigurationProperties(OtlpKafkaTracingProperties.class)
public class OtlpKafkaTracingAutoConfiguration {

    /** Micrometer Tracing копирует эти записи baggage на каждый спан, поэтому их ключи тоже искомые. */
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
     * Продюсер намеренно не является бином: будучи бином, Spring остановил бы его вместе с другими бинами жизненного
     * цикла, до того как провайдер трейсера экспортирует свои последние спаны. Вместо этого экспортёр закрывает его
     * при завершении работы.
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
     * Совпадает с методами, аннотированными {@link TraceAttribute} или {@link TraceAttributes}, в том числе когда
     * аннотация объявлена на методе интерфейса или суперкласса. Инфраструктурная роль, поэтому совет применяется тем
     * создателем авто-прокси, который регистрирует Spring Boot, включая используемый, когда AspectJ нет в classpath.
     * Статический, потому что советы создаются раньше обычных бинов; поэтому реестр ключей запрашивается при первом
     * использовании.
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
