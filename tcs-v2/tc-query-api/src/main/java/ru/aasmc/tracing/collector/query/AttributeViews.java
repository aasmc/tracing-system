package ru.aasmc.tracing.collector.query;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Преобразует хранимые JSON-колонки атрибутов в типизированные {@link AttributeView}. Тип восстанавливается по
 * форме JSON: целое число — {@code int} (значением идёт десятичная строка, чтобы 64-битные значения не теряли
 * точность в JavaScript), число с дробной частью — {@code double}, объект из одного ключа {@code $bytes} —
 * {@code bytes} со строкой base64, любой другой объект — {@code kvlist}, массив — {@code array}, JSON
 * {@code null} (значение OTLP без установленного поля) — {@code empty} со значением {@code null}. Строки
 * {@code "NaN"} и {@code "Infinity"}, которыми хранятся нечисловые double, читаются обратно как {@code string}:
 * по форме JSON их не отличить от обычных строк.
 */
final class AttributeViews {

    private static final TypeReference<Map<String, Object>> ATTRIBUTE_MAP = new TypeReference<>() {};

    private AttributeViews() {}

    /** Атрибуты из хранимого JSON-объекта; порядок ключей сохраняется. */
    static List<AttributeView> read(String attributesJson, ObjectMapper mapper) {
        return of(mapper.readValue(attributesJson, ATTRIBUTE_MAP));
    }

    /** Атрибуты из уже разобранной карты «ключ → JSON-значение». */
    static List<AttributeView> of(Map<String, Object> values) {
        List<AttributeView> views = new ArrayList<>(values.size());
        values.forEach((key, value) -> views.add(view(key, value)));
        return views;
    }

    private static AttributeView view(String key, @Nullable Object value) {
        return switch (value) {
            case null -> new AttributeView(key, "empty", null);
            case String string -> new AttributeView(key, "string", string);
            case Boolean bool -> new AttributeView(key, "bool", bool);
            case Double doubleValue -> new AttributeView(key, "double", doubleValue);
            case Float floatValue -> new AttributeView(key, "double", floatValue.doubleValue());
            case java.math.BigDecimal bigDecimal -> new AttributeView(key, "double", bigDecimal.doubleValue());
            case Number number -> new AttributeView(key, "int", number.toString());
            case Map<?, ?> map -> mapView(key, map);
            case List<?> list -> new AttributeView(key, "array", plainList(list));
            default -> throw new IllegalStateException("unexpected JSON value of " + value.getClass() + " for " + key);
        };
    }

    private static AttributeView mapView(String key, Map<?, ?> map) {
        Object bytes = bytesOf(map);
        if (bytes != null) {
            return new AttributeView(key, "bytes", bytes);
        }
        Map<String, Object> plain = new LinkedHashMap<>();
        map.forEach((nestedKey, nestedValue) -> plain.put(String.valueOf(nestedKey), plain(nestedValue)));
        return new AttributeView(key, "kvlist", plain);
    }

    /** Значение единственного ключа {@code $bytes}, если карта — кодировка байтового значения. */
    private static @Nullable Object bytesOf(Map<?, ?> map) {
        if (map.size() == 1 && map.containsKey("$bytes")) {
            Object bytes = map.get("$bytes");
            return bytes instanceof String ? bytes : null;
        }
        return null;
    }

    private static List<@Nullable Object> plainList(List<?> values) {
        List<@Nullable Object> plain = new ArrayList<>(values.size());
        values.forEach(value -> plain.add(plain(value)));
        return plain;
    }

    private static @Nullable Object plain(@Nullable Object value) {
        return switch (value) {
            case null -> null;
            case String string -> string;
            case Boolean bool -> bool;
            case Double doubleValue -> doubleValue;
            case Float floatValue -> floatValue.doubleValue();
            case java.math.BigDecimal bigDecimal -> bigDecimal.doubleValue();
            case Number number -> number.toString();
            case Map<?, ?> map -> {
                Object bytes = bytesOf(map);
                if (bytes != null) {
                    yield bytes;
                }
                Map<String, Object> nested = new LinkedHashMap<>();
                map.forEach((key, nestedValue) -> nested.put(String.valueOf(key), plain(nestedValue)));
                yield nested;
            }
            case List<?> list -> plainList(list);
            default -> throw new IllegalStateException("unexpected JSON value " + value.getClass());
        };
    }
}
