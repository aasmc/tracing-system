package ru.aasmc.tracing.collector.persistence;

import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.List;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue;
import ru.aasmc.tracing.collector.domain.attribute.Attributes;
import ru.aasmc.tracing.collector.domain.trace.DroppedCounts;
import ru.aasmc.tracing.collector.domain.trace.SpanEvent;
import ru.aasmc.tracing.collector.domain.trace.SpanLink;

/**
 * Кодирует доменные значения в JSON, который хранится в {@code jsonb}-колонках таблицы спанов. Значения
 * атрибутов сохраняют свои типы JSON: целые — целыми числами, double — числами с дробной частью или экспонентой,
 * {@code NaN} и бесконечности — строками, массивы байт — как {@code {"$bytes": "<base64>"}}, списки пар — как
 * {@code {"$kvlist": {...}}}, а значение OTLP без установленного поля — как {@code null}. Тег {@code $kvlist}
 * делает кодировку однозначной: kvlist с единственным ключом {@code $bytes} или {@code $kvlist} не спутать с
 * обёрткой. Энкодер без JSON-библиотеки: формы зафиксированы тестами кодировок.
 */
public final class OtlpJson {

    private OtlpJson() {}

    /** Карта атрибутов как JSON-объект в порядке карты; {@code "{}"}, если пуста. */
    public static String attributes(Attributes attributes) {
        StringBuilder json = new StringBuilder("{");
        boolean[] first = {true};
        attributes.values().forEach((key, value) -> {
            if (!first[0]) {
                json.append(',');
            }
            first[0] = false;
            json.append(quote(key)).append(':').append(value(value));
        });
        return json.append('}').toString();
    }

    /** События спана как JSON-массив объектов {@code {"time", "name", "attributes", "dropped"}}. */
    public static String events(List<SpanEvent> events) {
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < events.size(); i++) {
            SpanEvent event = events.get(i);
            if (i > 0) {
                json.append(',');
            }
            json.append("{\"time\":")
                    .append(quote(
                            DateTimeFormatter.ISO_INSTANT.format(event.time().toInstant())))
                    .append(",\"name\":")
                    .append(quote(event.name()))
                    .append(",\"attributes\":")
                    .append(attributes(event.attributes()))
                    .append(",\"dropped\":")
                    .append(event.droppedAttributes())
                    .append('}');
        }
        return json.append(']').toString();
    }

    /** Ссылки спана как JSON-массив объектов {@code {"traceId", "spanId", "traceState", "attributes", "dropped"}}. */
    public static String links(List<SpanLink> links) {
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < links.size(); i++) {
            SpanLink link = links.get(i);
            if (i > 0) {
                json.append(',');
            }
            json.append("{\"traceId\":")
                    .append(quote(link.traceId().toHex()))
                    .append(",\"spanId\":")
                    .append(quote(link.spanId().toHex()))
                    .append(",\"traceState\":")
                    .append(quote(link.traceState()))
                    .append(",\"attributes\":")
                    .append(attributes(link.attributes()))
                    .append(",\"dropped\":")
                    .append(link.droppedAttributes())
                    .append('}');
        }
        return json.append(']').toString();
    }

    /** Счётчики потерянного как {@code {"attributes": n, "events": n, "links": n}}. */
    public static String droppedCounts(DroppedCounts dropped) {
        return "{\"attributes\":" + dropped.attributes()
                + ",\"events\":" + dropped.events()
                + ",\"links\":" + dropped.links()
                + '}';
    }

    private static String value(AttributeValue value) {
        return switch (value) {
            case AttributeValue.StringValue(String text) -> quote(text);
            case AttributeValue.BoolValue(boolean bool) -> Boolean.toString(bool);
            case AttributeValue.IntValue(long number) -> Long.toString(number);
            case AttributeValue.DoubleValue(double number) -> doubleForm(number);
            case AttributeValue.ArrayValue(List<AttributeValue> values) -> array(values);
            case AttributeValue.KeyValueListValue(Attributes values) -> "{\"$kvlist\":" + attributes(values) + '}';
            case AttributeValue.BytesValue(byte[] bytes) ->
                "{\"$bytes\":" + quote(Base64.getEncoder().encodeToString(bytes)) + '}';
            case AttributeValue.EmptyValue ignored -> "null";
        };
    }

    private static String array(List<AttributeValue> values) {
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                json.append(',');
            }
            json.append(value(values.get(i)));
        }
        return json.append(']').toString();
    }

    /** Конечное double как число JSON — всегда с дробной частью или экспонентой; неконечные — строками. */
    private static String doubleForm(double number) {
        if (Double.isNaN(number)) {
            return quote("NaN");
        }
        if (number == Double.POSITIVE_INFINITY) {
            return quote("Infinity");
        }
        if (number == Double.NEGATIVE_INFINITY) {
            return quote("-Infinity");
        }
        return Double.toString(number);
    }

    /** Строка как строковый литерал JSON, с кавычками и экранированием. */
    public static String quote(String text) {
        StringBuilder json = new StringBuilder(text.length() + 2).append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\\') {
                json.append('\\').append(c);
            } else if (c < 0x20) {
                json.append(String.format("\\u%04x", (int) c));
            } else {
                json.append(c);
            }
        }
        return json.append('"').toString();
    }
}
