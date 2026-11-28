package ru.aasmc.tracing.starter;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Adds several attributes to the current span from one method. Java requires the element of a container for a
 * repeatable annotation to be named {@code value}, so repeating {@link TraceAttribute} means the same as listing the
 * attributes here.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface TraceAttributes {

    TraceAttribute[] value();
}
