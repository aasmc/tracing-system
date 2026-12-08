package ru.aasmc.tracing.collector.query;

import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Переводит таймаут OpenSearch в тот же RFC 9457 ответ, что JDBC {@link QueryTransactions}. Частичные документы в
 * обработчик не попадают: strict read session отклоняет их до формирования доменного результата.
 */
@RestControllerAdvice
class OpenSearchQueryExceptionHandler {

    private final QueryProperties properties;

    OpenSearchQueryExceptionHandler(QueryProperties properties) {
        this.properties = properties;
    }

    @ExceptionHandler(QueryTimeoutException.class)
    ProblemDetail timeout(QueryTimeoutException exception) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.SERVICE_UNAVAILABLE,
                "query exceeded the statement timeout of " + properties.statementTimeout()
                        + "; add another criterion, remove grouping or narrow the time range");
        problem.setTitle("QUERY_TIMEOUT");
        problem.setProperty("code", "QUERY_TIMEOUT");
        return problem;
    }
}
