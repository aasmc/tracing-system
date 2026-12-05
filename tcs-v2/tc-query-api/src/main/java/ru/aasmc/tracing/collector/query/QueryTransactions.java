package ru.aasmc.tracing.collector.query;

import java.sql.SQLException;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Выполняет чтения сервисов в одной read-only транзакции PostgreSQL REPEATABLE READ. Первый SELECT устанавливает
 * срок оператора и открывает общий snapshot до вызова работы: routing, spans, resources, summary и metadata одного
 * запроса видят одно состояние даже при concurrent drop/expiry/commit. Таймаут задаётся на транзакцию через
 * {@code set_config('statement_timeout', …, true)} — параметризуемый эквивалент {@code SET LOCAL}. Прерывание по
 * таймауту (SQLSTATE {@code 57014}) превращается в {@link QueryTimeoutException}; остальные ошибки базы
 * пробрасываются как есть.
 */
@Component
class QueryTransactions {

    private static final String STATEMENT_TIMEOUT_SQLSTATE = "57014";

    private final TransactionTemplate transactions;
    private final NamedParameterJdbcTemplate jdbc;
    private final Duration timeout;

    QueryTransactions(
            PlatformTransactionManager transactionManager,
            NamedParameterJdbcTemplate jdbc,
            QueryProperties properties) {
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setReadOnly(true);
        this.transactions.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.jdbc = jdbc;
        this.timeout = properties.statementTimeout();
    }

    /** Выполняет {@code work} в одной транзакции чтения с таймаутом оператора. */
    <T> T read(Supplier<T> work) {
        try {
            return transactions.execute(status -> {
                Objects.requireNonNull(
                        jdbc.queryForObject(
                                "SELECT set_config('statement_timeout', :timeout, true)",
                                Map.of("timeout", Long.toString(timeout.toMillis())),
                                String.class),
                        "set_config returned no row");
                return work.get();
            });
        } catch (DataAccessException exception) {
            if (isStatementTimeout(exception)) {
                throw new QueryTimeoutException("query exceeded the statement timeout of " + timeout, exception);
            }
            throw exception;
        }
    }

    private static boolean isStatementTimeout(DataAccessException exception) {
        Throwable cause = exception;
        while (cause != null) {
            if (cause instanceof SQLException sqlException
                    && STATEMENT_TIMEOUT_SQLSTATE.equals(sqlException.getSQLState())) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }
}
