package ru.aasmc.tracing.collector.domain;

/** Виды нарушенных бизнес-правил, достаточно стабильные, чтобы показываться клиентам как коды ошибок. */
public enum ViolationCode {
    INVALID_TRACE_ID,
    INVALID_SPAN_ID,
    INVALID_TIME,
    INVALID_SPAN,
    INVALID_TRACE_SUMMARY,
    INVALID_RETENTION_WINDOW,
    INVALID_IMPORTANT_TRACE_RETENTION,
    INVALID_ANALYTICS_WIDGET,
    INVALID_IMPORTANT_TRACE_RULE,
    INVALID_OPERATION_DEFINITION,
    INVALID_WALK_LIMITS,
    KEY_NOT_IN_DEFINITION
}
