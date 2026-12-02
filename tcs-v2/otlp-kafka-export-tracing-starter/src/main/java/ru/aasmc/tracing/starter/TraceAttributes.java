package ru.aasmc.tracing.starter;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Добавляет несколько атрибутов к текущему спану из одного метода. Java требует, чтобы элемент контейнера для
 * повторяемой аннотации назывался {@code value}, поэтому повторение {@link TraceAttribute} означает то же, что и
 * перечисление атрибутов здесь.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface TraceAttributes {

    TraceAttribute[] value();
}
