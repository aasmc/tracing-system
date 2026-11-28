package ru.aasmc.tracing.starter;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Adds an attribute to the current span after the annotated method returns normally. The value is a SpEL expression
 * whose root object is the return value; {@code #result}, the arguments by name ({@code #clientId}), by position
 * ({@code #p0}, {@code #a0}) and {@code #args} are available as variables. The annotation may also be declared on an
 * interface method; it may be repeated, or several may be grouped in {@link TraceAttributes}.
 *
 * <p>Strings, booleans, integral and floating-point numbers keep their type; any other value is set as its
 * {@code toString()}. A {@code null} value sets nothing. A failing expression is logged and never affects the method.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Repeatable(TraceAttributes.class)
public @interface TraceAttribute {

    /** The attribute key. */
    String key();

    /** The SpEL expression that computes the attribute value. */
    String value();

    /** Whether the trace backend indexes this attribute so that traces can be found by its value. */
    boolean searchable() default true;
}
