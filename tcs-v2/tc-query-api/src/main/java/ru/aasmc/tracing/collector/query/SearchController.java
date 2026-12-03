package ru.aasmc.tracing.collector.query;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;

/**
 * Поиск трейсов по атрибутам и автодополнение ключей. Критерии приходят параметрами {@code attr.<ключ>=<значение>}
 * и читаются из сырого запроса: ключи динамические, поэтому как параметры OpenAPI они не объявлены — вместо
 * этого документ описывает их расширением {@code x-attr-criteria} (префикс, строковые значения, повтор
 * параметра как отдельное «И»-условие), которое добавляет {@link OpenApiConfiguration}; остальные параметры
 * объявлены явно. Префикс снимается здесь, каждое значение каждого параметра становится критерием, остальной
 * разбор и все коды ошибок — в {@link AttributeSearch}. Предупреждения о применённых послаблениях (например,
 * обрезанное начало диапазона) уходят заголовками {@code Warning} по RFC 7234: {@code 299 - "<текст>"}, по
 * одному заголовку на предупреждение.
 */
@RestController
@RequestMapping("/api/v2")
class SearchController {

    private static final String ATTRIBUTE_PREFIX = "attr.";
    private static final String WARNING_HEADER = "Warning";

    private final AttributeSearch search;

    SearchController(AttributeSearch search) {
        this.search = search;
    }

    @GetMapping("/traces")
    ResponseEntity<TraceSearchPage> search(
            HttpServletRequest request,
            @RequestParam(required = false) @Nullable String from,
            @RequestParam(required = false) @Nullable String to,
            @RequestParam(required = false) @Nullable Integer limit,
            @RequestParam(required = false) @Nullable String cursor) {
        List<KeyValue> criteria = request.getParameterMap().entrySet().stream()
                .filter(param -> param.getKey().startsWith(ATTRIBUTE_PREFIX))
                .flatMap(param -> Arrays.stream(param.getValue())
                        .map(value -> new KeyValue(param.getKey().substring(ATTRIBUTE_PREFIX.length()), value)))
                .toList();
        SearchCriteria parsed = search.parseCriteria(criteria, from, to, limit, cursor);
        TraceSearchPage page = search.search(parsed);
        return ResponseEntity.ok()
                .headers(headers ->
                        parsed.warnings().forEach(warning -> headers.add(WARNING_HEADER, "299 - \"" + warning + "\"")))
                .body(page);
    }

    @GetMapping("/attribute-keys")
    List<String> attributeKeys() {
        return search.attributeKeys();
    }
}
