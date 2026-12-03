package ru.aasmc.tracing.collector.query;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * Чтение одиночных трейсов и спанов. Идентификаторы в путях — шестнадцатеричные строки (32 символа у трейса,
 * 16 у спана, регистр любой); неразбираемый идентификатор — {@code INVALID_TRACE_ID}/{@code INVALID_SPAN_ID},
 * а не ошибка сервера.
 */
@RestController
@RequestMapping("/api/v2")
class TraceController {

    private final TraceAssembler assembler;
    private final BusinessOperationService operations;

    TraceController(TraceAssembler assembler, BusinessOperationService operations) {
        this.assembler = assembler;
        this.operations = operations;
    }

    @GetMapping("/traces/{traceId}")
    TraceView trace(@PathVariable String traceId) {
        return assembler.assemble(TraceId.parse(traceId));
    }

    @GetMapping("/spans/{spanId}")
    SpanMatches span(@PathVariable String spanId) {
        return assembler.spanMatches(SpanId.parse(spanId));
    }

    @GetMapping("/traces/{traceId}/business-operations")
    List<BusinessOperationView> traceOperations(@PathVariable String traceId) {
        return operations.operationsOf(TraceId.parse(traceId));
    }
}
