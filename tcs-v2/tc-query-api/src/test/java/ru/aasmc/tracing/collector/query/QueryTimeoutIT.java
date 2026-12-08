package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.testinfra.TestIds;
import ru.aasmc.tracing.testinfra.TestRoles;

/**
 * Таймаут OpenSearch превращается в ошибку доступа к данным и существующий ProblemDetail, без частичных данных.
 */
@QueryApiIT(properties = {"tcs.query.statement-timeout=500ms", "tc.test.opensearch-timeout=true"})
class QueryTimeoutIT {

    private final AttributeSearch search;

    QueryTimeoutIT(AttributeSearch search) {
        this.search = search;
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
    @DisplayName("OpenSearch timed_out сообщается как ошибка доступа с указанием таймаута")
    void given_openSearchTimeout_when_searched_then_queryTimeout() {
        SearchCriteria criteria = new SearchCriteria(
                List.of(new KeyValue("tcs.test.search-key", TestIds.name("v"))),
                Instant.parse("2035-06-01T00:00:00Z"),
                Instant.parse("2035-06-01T01:00:00Z"),
                10,
                null,
                List.of());
        TestRoles.clear();
        TimeoutOpenSearchClient.timeoutSearches();
        try {
            assertThatThrownBy(() -> search.search(criteria))
                    .isInstanceOf(DataAccessException.class)
                    .hasMessageContaining("timed out");
        } finally {
            TimeoutOpenSearchClient.reset();
        }
    }
}
