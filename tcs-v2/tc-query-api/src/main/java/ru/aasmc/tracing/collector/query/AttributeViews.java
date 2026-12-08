package ru.aasmc.tracing.collector.query;

import java.util.ArrayList;
import java.util.Comparator;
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
 * {@code bytes} со строкой base64, объект из одного ключа {@code $kvlist} — {@code kvlist} из вложенной карты
 * (тег делает кодировку однозначной: kvlist с единственным ключом {@code $bytes} или {@code $kvlist} остаётся
 * kvlist), любой другой объект — тоже {@code kvlist} (строки, записанные до введения тега), массив —
 * {@code array}, JSON {@code null} (значение OTLP без установленного поля) — {@code empty} со значением
 * {@code null}. Строки {@code "NaN"} и {@code "Infinity"}, которыми хранятся нечисловые double, читаются обратно
 * как {@code string}: по форме JSON их не отличить от обычных строк.
 */
final class AttributeViews {

    private static final TypeReference<Map<String, Object>> ATTRIBUTE_MAP = new TypeReference<>() {};

    private AttributeViews() {}

    /** Атрибуты из хранимого JSON-объекта; порядок ключей повторяет прежний jsonb: длина, затем лексикография. */
    static List<AttributeView> read(String attributesJson, ObjectMapper mapper) {
        return of(mapper.readValue(attributesJson, ATTRIBUTE_MAP));
    }

    /** Атрибуты из уже разобранной карты «ключ → JSON-значение» в прежнем jsonb-порядке. */
    static List<AttributeView> of(Map<String, Object> values) {
        List<AttributeView> views = new ArrayList<>(values.size());
        ordered(values).forEach(entry -> views.add(view(entry.getKey(), entry.getValue())));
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
        return new AttributeView(key, "kvlist", kvlistOf(map));
    }

    /** Значение единственного ключа {@code $bytes}, если карта — кодировка байтового значения. */
    private static @Nullable Object bytesOf(Map<?, ?> map) {
        if (map.size() == 1 && map.containsKey("$bytes")) {
            Object bytes = map.get("$bytes");
            return bytes instanceof String ? bytes : null;
        }
        return null;
    }

    /**
     * Содержимое kvlist: карта из-под тега {@code $kvlist}, если он есть, иначе сама карта (кодировка до тега);
     * значения разбираются рекурсивно.
     */
    private static Map<String, Object> kvlistOf(Map<?, ?> map) {
        Map<?, ?> content = map;
        if (map.size() == 1 && map.get("$kvlist") instanceof Map<?, ?> tagged) {
            content = tagged;
        }
        Map<String, Object> plain = new LinkedHashMap<>();
        ordered(content).forEach(entry -> plain.put(String.valueOf(entry.getKey()), plain(entry.getValue())));
        return plain;
    }

    /** Повторяет детерминированный порядок jsonb на любом уровне вложенности, независимо от порядка _source. */
    private static <K, V> List<Map.Entry<K, V>> ordered(Map<K, V> values) {
        return values.entrySet().stream()
                .sorted(Comparator.comparingInt((Map.Entry<?, ?> entry) ->
                                String.valueOf(entry.getKey()).length())
                        .thenComparing(entry -> String.valueOf(entry.getKey())))
                .toList();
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
                yield kvlistOf(map);
            }
            case List<?> list -> plainList(list);
            default -> throw new IllegalStateException("unexpected JSON value " + value.getClass());
        };
    }
}
