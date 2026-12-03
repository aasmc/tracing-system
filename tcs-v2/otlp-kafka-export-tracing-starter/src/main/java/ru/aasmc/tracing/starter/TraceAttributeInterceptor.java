package ru.aasmc.tracing.starter;

import io.opentelemetry.api.trace.Span;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.expression.AnnotatedElementKey;
import org.springframework.context.expression.MethodBasedEvaluationContext;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.Expression;
import org.springframework.expression.ParseException;
import org.springframework.expression.spel.standard.SpelExpressionParser;

/**
 * Устанавливает атрибуты {@link TraceAttribute} и {@link TraceAttributes} на текущем спане после возврата метода и
 * регистрирует ключи искомых атрибутов. Выражения разбираются один раз на метод и класс-цель; выражение, которое не
 * удалось разобрать, логируется и игнорируется.
 */
public class TraceAttributeInterceptor implements MethodInterceptor {

    private static final Logger log = LoggerFactory.getLogger(TraceAttributeInterceptor.class);

    private final Supplier<SearchableAttributeKeys> searchableKeys;
    private final SpelExpressionParser parser = new SpelExpressionParser();
    private final ParameterNameDiscoverer parameterNames = new DefaultParameterNameDiscoverer();
    private final Map<AnnotatedElementKey, MethodAttributes> attributesByMethod = new ConcurrentHashMap<>();

    /** {@code searchableKeys} разрешается при первом вызове, поэтому перехватчик может существовать раньше этого бина. */
    public TraceAttributeInterceptor(Supplier<SearchableAttributeKeys> searchableKeys) {
        this.searchableKeys = searchableKeys;
    }

    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {
        Object result = invocation.proceed();
        Class<?> targetClass = AopUtils.getTargetClass(invocation.getThis());
        MethodAttributes attributes = attributesByMethod.computeIfAbsent(
                new AnnotatedElementKey(invocation.getMethod(), targetClass),
                ignored -> compile(invocation.getMethod(), targetClass));
        // имена параметров берутся из метода реализации: аннотации могут быть объявлены на интерфейсе
        MethodBasedEvaluationContext context = new MethodBasedEvaluationContext(
                result, attributes.method(), invocation.getArguments(), parameterNames);
        context.setVariable("result", result);
        context.setVariable("args", invocation.getArguments());
        Span span = Span.current();
        for (CompiledAttribute attribute : attributes.compiled()) {
            attribute.applyTo(span, context, result, attributes.method());
        }
        return result;
    }

    private MethodAttributes compile(Method method, Class<?> targetClass) {
        Method specific = AopUtils.getMostSpecificMethod(method, targetClass);
        List<CompiledAttribute> compiled = new ArrayList<>();
        for (TraceAttribute annotation :
                AnnotatedElementUtils.findMergedRepeatableAnnotations(specific, TraceAttribute.class)) {
            try {
                compiled.add(new CompiledAttribute(annotation, parser.parseExpression(annotation.value())));
            } catch (ParseException exception) {
                // компилируется один раз на метод, поэтому это логируется однократно, а атрибут больше не
                // предпринимается
                log.warn(
                        "Ignoring trace attribute {} = {} on {}: the expression cannot be parsed",
                        annotation.key(),
                        annotation.value(),
                        specific,
                        exception);
            }
        }
        return new MethodAttributes(specific, List.copyOf(compiled));
    }

    private record MethodAttributes(Method method, List<CompiledAttribute> compiled) {}

    private final class CompiledAttribute {

        private final TraceAttribute annotation;
        private final Expression expression;

        CompiledAttribute(TraceAttribute annotation, Expression expression) {
            this.annotation = annotation;
            this.expression = expression;
        }

        void applyTo(Span span, EvaluationContext context, Object result, Method method) {
            Object value;
            try {
                value = expression.getValue(context);
            } catch (RuntimeException exception) {
                if (result == null) {
                    log.debug(
                            "Skipped trace attribute {} = {} on {}: the method returned null",
                            annotation.key(),
                            annotation.value(),
                            method);
                } else {
                    log.warn(
                            "Failed to evaluate trace attribute {} = {} on {}",
                            annotation.key(),
                            annotation.value(),
                            method,
                            exception);
                }
                return;
            }
            if (value == null) {
                return;
            }
            try {
                setTyped(span, annotation.key(), value);
                if (annotation.searchable()) {
                    searchableKeys.get().add(annotation.key());
                }
            } catch (RuntimeException exception) {
                // трассировка никогда не ломает бизнес-метод: сбой преобразования значения (например, toString)
                // или регистрации ключа логируется, а остальные атрибуты применяются
                log.warn(
                        "Failed to apply trace attribute {} = {} on {}",
                        annotation.key(),
                        annotation.value(),
                        method,
                        exception);
            }
        }
    }

    private static void setTyped(Span span, String key, Object value) {
        switch (value) {
            case Boolean bool -> span.setAttribute(key, bool);
            case Long number -> span.setAttribute(key, number);
            case Integer number -> span.setAttribute(key, number.longValue());
            case Short number -> span.setAttribute(key, number.longValue());
            case Byte number -> span.setAttribute(key, number.longValue());
            case Double number -> span.setAttribute(key, number);
            case Float number -> span.setAttribute(key, number.doubleValue());
            default -> span.setAttribute(key, value.toString());
        }
    }
}
