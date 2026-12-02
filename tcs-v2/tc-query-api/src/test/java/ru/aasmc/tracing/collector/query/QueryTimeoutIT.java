package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.testinfra.TestIds;
import ru.aasmc.tracing.testinfra.TestRoles;

/**
 * Таймаут оператора превращается в {@link QueryTimeoutException}. Блокировка таблиц из отдельной транзакции
 * гарантированно останавливает поиск дольше таймаута (500 мс из свойств класса) без единой паузы в потоке теста.
 */
@QueryApiIT(properties = "tcs.query.statement-timeout=500ms")
class QueryTimeoutIT {

    private final AttributeSearch search;
    private final DataSource dataSource;

    @Autowired
    QueryTimeoutIT(AttributeSearch search, DataSource dataSource) {
        this.search = search;
        this.dataSource = dataSource;
    }

    @BeforeEach
    void queryRole() {
        TestRoles.asQuery();
    }

    @AfterEach
    void clearRole() {
        TestRoles.clear();
    }

    @Test
    @DisplayName("поиск, заблокированный дольше таймаута оператора, сообщается как таймаут запроса")
    void given_lockedTables_when_searched_then_queryTimeout() throws Exception {
        SearchCriteria criteria = new SearchCriteria(
                List.of(new KeyValue("tcs.test.search-key", TestIds.name("v"))),
                Instant.parse("2035-06-01T00:00:00Z"),
                Instant.parse("2035-06-01T01:00:00Z"),
                10,
                null,
                List.of());
        // блокирующая транзакция идёт суперпользователем (роль снимается до выдачи соединения), поиск — под tc_query
        TestRoles.clear();
        try (Connection blocker = dataSource.getConnection();
                Statement statement = blocker.createStatement()) {
            TestRoles.asQuery();
            blocker.setAutoCommit(false);
            statement.execute("LOCK TABLE tc.span IN ACCESS EXCLUSIVE MODE");
            statement.execute("LOCK TABLE tc.trace_attribute IN ACCESS EXCLUSIVE MODE");

            assertThatThrownBy(() -> search.search(criteria)).isInstanceOf(QueryTimeoutException.class);
        }
    }
}
