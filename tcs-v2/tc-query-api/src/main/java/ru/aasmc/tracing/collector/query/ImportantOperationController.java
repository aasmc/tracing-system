package ru.aasmc.tracing.collector.query;

import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Keyset API важных операций; существующий operation detail остаётся drill-down адресом. */
@RestController
@RequestMapping("/api/v2/important-operations")
class ImportantOperationController {

    private final ImportantOperationService operations;

    ImportantOperationController(ImportantOperationService operations) {
        this.operations = operations;
    }

    @GetMapping
    ImportantOperationPage search(
            @RequestParam(required = false) @Nullable String definition,
            @RequestParam(defaultValue = "false") boolean errorsOnly,
            @RequestParam(required = false) @Nullable String from,
            @RequestParam(required = false) @Nullable String to,
            @RequestParam(required = false) @Nullable Integer limit,
            @RequestParam(required = false) @Nullable String cursor) {
        return operations.search(definition, errorsOnly, from, to, limit, cursor);
    }
}
