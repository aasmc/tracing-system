package ru.aasmc.tracing.collector.query;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import ru.aasmc.tracing.collector.domain.DomainViolationException;

/**
 * Переводит исключения прикладного API в RFC 9457 {@link ProblemDetail} со стабильным свойством {@code code}:
 * нарушения параметров — 400, отсутствующие объекты — 404, таймаут оператора — 503 с подсказкой, как разгрузить
 * запрос. Коды {@code INVALID_TRACE_ID}/{@code INVALID_SPAN_ID} приходят из доменного разбора идентификаторов,
 * поэтому неразбираемый идентификатор в пути — 400, а не 500.
 */
@RestControllerAdvice
class QueryApiExceptionHandler {

    @ExceptionHandler(QueryViolationException.class)
    ProblemDetail violation(QueryViolationException exception) {
        HttpStatus status = switch (exception.code()) {
            case NO_CRITERIA,
                    TOO_MANY_CRITERIA,
                    INVALID_TIME_RANGE,
                    INVALID_CURSOR,
                    INVALID_ANALYTICS_WINDOW,
                    ANALYTICS_WINDOW_TOO_LARGE,
                    INVALID_REQUEST_PARAMETER,
                    INVALID_SETTINGS_ID,
                    UNKNOWN_ATTRIBUTE_KEY,
                    UNKNOWN_WIDGET_DEFINITION,
                    UNKNOWN_OPERATION_DEFINITION -> HttpStatus.BAD_REQUEST;
            case TRACE_NOT_FOUND, UNKNOWN_DEFINITION, WIDGET_NOT_FOUND, IMPORTANT_RULE_NOT_FOUND ->
                HttpStatus.NOT_FOUND;
            case SETTINGS_VERSION_CONFLICT -> HttpStatus.CONFLICT;
        };
        return problem(status, exception.code().name(), exception.getMessage());
    }

    /** Duplicate deterministic settings ID использует тот же HTTP 409, что и устаревшая domain version. */
    @ExceptionHandler(DuplicateKeyException.class)
    ProblemDetail duplicateSettings(DuplicateKeyException exception) {
        return problem(HttpStatus.CONFLICT, QueryErrorCode.SETTINGS_VERSION_CONFLICT.name(), exception.getMessage());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ProblemDetail invalidRequestParameter(MethodArgumentTypeMismatchException exception) {
        return problem(HttpStatus.BAD_REQUEST, QueryErrorCode.INVALID_REQUEST_PARAMETER.name(), exception.getMessage());
    }

    @ExceptionHandler(DomainViolationException.class)
    ProblemDetail domainViolation(DomainViolationException exception) {
        // до REST-слоя доходят только нарушения входных данных и доменных настроек
        return problem(HttpStatus.BAD_REQUEST, exception.code().name(), exception.getMessage());
    }

    @ExceptionHandler(QueryTimeoutException.class)
    ProblemDetail timeout(QueryTimeoutException exception) {
        return problem(
                HttpStatus.SERVICE_UNAVAILABLE,
                "QUERY_TIMEOUT",
                exception.getMessage() + "; add another criterion, remove grouping or narrow the time range");
    }

    private static ProblemDetail problem(HttpStatus status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(code);
        problem.setProperty("code", code);
        return problem;
    }
}
