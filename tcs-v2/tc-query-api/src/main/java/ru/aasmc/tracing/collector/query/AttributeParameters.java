package ru.aasmc.tracing.collector.query;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.List;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;

/** Читает повторяемые {@code attr.<key>=<value>} без изменения их порядка внутри параметра. */
final class AttributeParameters {

    private static final String PREFIX = "attr.";

    private AttributeParameters() {}

    static List<KeyValue> read(HttpServletRequest request) {
        return request.getParameterMap().entrySet().stream()
                .filter(param -> param.getKey().startsWith(PREFIX))
                .flatMap(param -> Arrays.stream(param.getValue())
                        .map(value -> new KeyValue(param.getKey().substring(PREFIX.length()), value)))
                .toList();
    }
}
