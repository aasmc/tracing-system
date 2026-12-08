package ru.aasmc.tracing.collector.query;

import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * Общая граница чтения сервисов. Согласованный snapshot обеспечивают OpenSearch PIT sessions, которые сервисы
 * открывают на конкретные index families; server-side timeout задаёт {@code OpenSearchQueryExecutor}, а его
 * нарушение переводит {@link OpenSearchQueryExceptionHandler}. JDBC transaction и statement_timeout здесь нет.
 */
@Component
class QueryTransactions {

    /** Выполняет работу в уже открытом вызывающим сервисом OpenSearch read session. */
    <T> T read(Supplier<T> work) {
        return work.get();
    }
}
