package ru.aasmc.tracing.collector.query;

import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import java.net.URI;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** CRUD глобальных правил важности; чтение требует read scope, mutation — admin scope. */
@RestController
@RequestMapping("/api/v2/important-rules")
class ImportantRuleSettingsController {

    private final ImportantRuleSettingsService rules;

    ImportantRuleSettingsController(ImportantRuleSettingsService rules) {
        this.rules = rules;
    }

    @GetMapping
    List<ImportantRuleResponse> list() {
        return rules.list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    ResponseEntity<ImportantRuleResponse> create(@RequestBody ImportantRuleCreateRequest request) {
        ImportantRuleResponse created = rules.create(request);
        return ResponseEntity.created(URI.create("/api/v2/important-rules/" + created.id()))
                .body(created);
    }

    @PutMapping("/{id}")
    ImportantRuleResponse update(
            @Parameter(schema = @Schema(type = "string", format = "uuid")) @PathVariable String id,
            @RequestBody ImportantRuleUpdateRequest request) {
        return rules.update(SettingsIds.parse(id), request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    ResponseEntity<Void> delete(
            @Parameter(schema = @Schema(type = "string", format = "uuid")) @PathVariable String id,
            @RequestParam long version) {
        rules.delete(SettingsIds.parse(id), version);
        return ResponseEntity.noContent().build();
    }
}
