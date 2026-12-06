package ru.aasmc.tracing.collector.query;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;

/**
 * Бизнес-операции: описания настроенных видов операций и чтение проекции от значения одного из её ключей.
 * Неизвестное имя определения — {@code UNKNOWN_DEFINITION}, ключ вне определения — {@code KEY_NOT_IN_DEFINITION}.
 */
@RestController
@RequestMapping("/api/v2")
class BusinessOperationController {

    private final BusinessOperationService operations;

    BusinessOperationController(BusinessOperationService operations) {
        this.operations = operations;
    }

    @GetMapping("/business-operation-definitions")
    List<BusinessOperationDefinitionView> definitions() {
        return operations.definitions();
    }

    @GetMapping("/business-operations/{definition}")
    BusinessOperationView operation(
            @PathVariable String definition, @RequestParam String key, @RequestParam String value) {
        return operations.operation(definition, new KeyValue(key, value));
    }
}
