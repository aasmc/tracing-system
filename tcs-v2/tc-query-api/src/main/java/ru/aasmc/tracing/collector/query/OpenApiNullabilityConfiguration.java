package ru.aasmc.tracing.collector.query;

import io.swagger.v3.oas.models.media.Schema;
import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.RecordComponent;
import org.jspecify.annotations.Nullable;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Учит документ OpenAPI читать jspecify {@code @Nullable} с компонентов записей представлений: Jackson и
 * springdoc аннотации типов не видят, поэтому свойство схемы для nullable-компонента получает {@code "null"} в
 * наборе типов — идиому OpenAPI 3.1. Схема ищет свою запись по имени (имя схемы — простое имя класса в пакете
 * модуля), аннотации читаются рефлексией по компонентам записи, поэтому таблицы полей не заводится и новые
 * представления верхнего уровня подхватываются сами. Свободная схема без объявленного типа (например,
 * {@code AttributeView.value}) уже допускает null и не сужается; вложенные записи без nullable-компонентов
 * остаются как есть.
 */
@Configuration(proxyBeanMethods = false)
class OpenApiNullabilityConfiguration {

    private static final String NULL_TYPE = "null";
    private static final String VIEWS_PACKAGE = "ru.aasmc.tracing.collector.query.";

    @Bean
    OpenApiCustomizer nullabilityCustomizer() {
        return openApi -> {
            if (openApi.getComponents() == null || openApi.getComponents().getSchemas() == null) {
                return;
            }
            openApi.getComponents().getSchemas().forEach((name, schema) -> {
                Class<?> recordClass = recordClassOf(name);
                if (recordClass != null) {
                    markNullableProperties(schema, recordClass);
                }
            });
        };
    }

    /** Запись представления по имени схемы или {@code null}, если схема не записи верхнего уровня модуля. */
    private static Class<?> recordClassOf(String schemaName) {
        try {
            Class<?> candidate = Class.forName(
                    VIEWS_PACKAGE + schemaName, false, OpenApiNullabilityConfiguration.class.getClassLoader());
            return candidate.isRecord() ? candidate : null;
        } catch (ClassNotFoundException exception) {
            return nestedSpanMatch(schemaName);
        }
    }

    /** Вложенная запись ответа span endpoint тоже участвует в nullability контракте. */
    private static Class<?> nestedSpanMatch(String schemaName) {
        for (Class<?> candidate : SpanMatches.class.getDeclaredClasses()) {
            if (candidate.isRecord() && candidate.getSimpleName().equals(schemaName)) {
                return candidate;
            }
        }
        return null;
    }

    private static void markNullableProperties(Schema<?> schema, Class<?> recordClass) {
        for (RecordComponent component : recordClass.getRecordComponents()) {
            if (!isNullable(component)) {
                continue;
            }
            Schema<?> property = schema.getProperties() == null
                    ? null
                    : schema.getProperties().get(component.getName());
            if (property == null) {
                continue;
            }
            // резолвер записывает простой тип в устаревшее одиночное поле: переносим его в набор типов,
            // чтобы 3.1-сериализация выдала массив [тип, "null"]
            if ((property.getTypes() == null || property.getTypes().isEmpty()) && property.getType() != null) {
                String singleType = property.getType();
                property.setType(null);
                property.addType(singleType);
            }
            // схема без объявленного типа уже допускает null; $ref-ссылки не сужаем и не оборачиваем
            if (property.getTypes() != null && !property.getTypes().isEmpty()) {
                property.addType(NULL_TYPE);
            }
        }
    }

    private static boolean isNullable(RecordComponent component) {
        for (Annotation annotation : component.getAnnotatedType().getAnnotations()) {
            if (annotation.annotationType() == Nullable.class) {
                return true;
            }
        }
        return isDeclaredNullable(component) || isDeclaredNullable(component.getAccessor());
    }

    private static boolean isDeclaredNullable(AnnotatedElement element) {
        return element != null && element.isAnnotationPresent(Nullable.class);
    }
}
