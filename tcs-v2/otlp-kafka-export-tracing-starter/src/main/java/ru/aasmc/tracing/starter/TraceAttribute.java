package ru.aasmc.tracing.starter;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Добавляет атрибут к текущему спану после нормального возврата аннотированного метода. Значение — выражение SpEL,
 * чей корневой объект — возвращаемое значение; доступны переменные {@code #result}, аргументы по имени
 * ({@code #clientId}), по позиции ({@code #p0}, {@code #a0}) и {@code #args}. Аннотация может быть объявлена и на
 * методе интерфейса; её можно повторять, а несколько можно сгруппировать в {@link TraceAttributes}.
 *
 * <p>Строки, булевы значения, целые и вещественные числа сохраняют свой тип; любое другое значение устанавливается
 * как его {@code toString()}. Значение {@code null} ничего не устанавливает. Падающее выражение логируется и никогда
 * не влияет на метод.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Repeatable(TraceAttributes.class)
public @interface TraceAttribute {

    /** Ключ атрибута. */
    String key();

    /** Выражение SpEL, вычисляющее значение атрибута. */
    String value();

    /** Индексирует ли бэкенд трейсов этот атрибут, чтобы трейсы можно было находить по его значению. */
    boolean searchable() default true;
}
