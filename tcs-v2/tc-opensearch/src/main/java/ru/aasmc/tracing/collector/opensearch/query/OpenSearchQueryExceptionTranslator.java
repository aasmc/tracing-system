package ru.aasmc.tracing.collector.opensearch.query;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.Locale;
import java.util.concurrent.TimeoutException;
import org.opensearch.client.opensearch._types.OpenSearchException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;

/**
 * Единообразно преобразует ошибки клиента и сервера OpenSearch в исключения доступа к данным. Таймаут никогда не
 * заменяется пустой или частичной выдачей: вызывающий код получает {@link QueryTimeoutException}, а остальные сбои
 * сохраняют исходную причину в {@link DataAccessResourceFailureException}.
 */
public final class OpenSearchQueryExceptionTranslator {

    /**
     * Создаёт исключение таймаута для ответа с {@code timed_out=true} или истёкшего клиентского ожидания.
     *
     * @param operation краткое имя операции без документов и значений критериев
     * @param cause исходная причина
     * @return исключение, которое REST-слой переводит в существующий ответ QUERY_TIMEOUT
     */
    public QueryTimeoutException timeout(String operation, Throwable cause) {
        return new QueryTimeoutException("OpenSearch query timed out: " + operation, cause);
    }

    /**
     * Преобразует проверенную ошибку транспорта или ошибку OpenSearch. HTTP 408/504, серверный тип timeout и
     * {@link SocketTimeoutException} относятся к таймауту; остальные статусы остаются ошибкой доступности.
     *
     * @param operation краткое имя операции
     * @param exception ошибка вызова
     * @return runtime-исключение с сохранённой причиной
     */
    public RuntimeException translate(String operation, Exception exception) {
        if (isTimeout(exception)) {
            return timeout(operation, exception);
        }
        return new DataAccessResourceFailureException(
                "OpenSearch query failed: " + operation + serverReason(exception), exception);
    }

    private String serverReason(Throwable failure) {
        if (!(failure instanceof OpenSearchException openSearchException)) {
            return "";
        }
        String reasons = openSearchException.error().rootCause().stream()
                .map(cause -> cause.type() + ": " + cause.reason())
                .distinct()
                .reduce((left, right) -> left + "; " + right)
                .orElse(openSearchException.error().reason());
        return reasons == null || reasons.isBlank() ? "" : "; " + reasons;
    }

    private boolean isTimeout(Throwable failure) {
        Throwable current = failure;
        while (current != null) {
            if (current instanceof SocketTimeoutException || current instanceof TimeoutException) {
                return true;
            }
            if (current instanceof OpenSearchException openSearchException) {
                if (openSearchException.status() == 408 || openSearchException.status() == 504) {
                    return true;
                }
                String type = openSearchException.error().type();
                if (type != null && type.toLowerCase(Locale.ROOT).contains("timeout")) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    /** Описывает серверный таймаут без обращения к транспортному статусу. */
    RuntimeException serverTimeout(String operation) {
        return timeout(operation, new TimeoutException("Server marked the OpenSearch search as timed out"));
    }

    /** Сохраняет проверенную ошибку удаления PIT как ошибку доступности. */
    RuntimeException cleanupFailure(IOException exception) {
        return translate("delete PIT", exception);
    }
}
