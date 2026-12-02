package ru.aasmc.tracing.collector.domain;

/** Kinds of broken business rules, stable enough to be shown to clients as error codes. */
public enum ViolationCode {
    INVALID_TRACE_ID,
    INVALID_SPAN_ID,
    INVALID_TIME,
    INVALID_SPAN,
    INVALID_TRACE_SUMMARY,
    INVALID_RETENTION_WINDOW,
    INVALID_OPERATION_DEFINITION,
    INVALID_WALK_LIMITS,
    KEY_NOT_IN_DEFINITION
}
