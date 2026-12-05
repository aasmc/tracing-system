package ru.aasmc.tracing.collector.query;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;
import ru.aasmc.tracing.collector.persistence.JdbcImportantTraceWriter;
import ru.aasmc.tracing.collector.persistence.JdbcPartitionRepository;
import ru.aasmc.tracing.collector.persistence.JdbcSpanBatchWriter;
import ru.aasmc.tracing.testinfra.RoleSwitchingDataSource;
import ru.aasmc.tracing.testinfra.TcContainers;
import ru.aasmc.tracing.testinfra.TestRoles;

/**
 * Datasource тестов модуля: входит суперпользователем контейнера — для {@code SET ROLE} членство не нужно — и
 * принимает роль {@code TestRoles} текущего потока на каждом выданном соединении, поэтому тесты идут под
 * боевыми ролями: фикстуры пишут под {@code tc_ingester}, чтения сервисов — под {@code tc_query}. Пишущие
 * адаптеры нужны только фикстурам, поэтому регистрируются здесь, а не в боевой конфигурации.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import({JdbcSpanBatchWriter.class, JdbcPartitionRepository.class, JdbcImportantTraceWriter.class})
class QueryApiTestDataSourceConfiguration {

    /**
     * Уступает дорогу боевой маршрутизации {@code QueryFallbackDataSourceConfiguration}, когда тест задаёт
     * {@code tcs.query.fallback-datasource.url}: такой тест проверяет настоящий отказ реплики.
     */
    @Bean(destroyMethod = "")
    @ConditionalOnExpression("''.equals('${tcs.query.fallback-datasource.url:}')")
    DataSource dataSource() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(TcContainers.postgres().getJdbcUrl());
        config.setUsername(TcContainers.postgres().getUsername());
        config.setPassword(TcContainers.postgres().getPassword());
        config.setMaximumPoolSize(4);
        config.setPoolName("tc-query-api-it");
        // каждое соединение TCS работает в UTC; опция JDBC URL не побеждает зону JVM по умолчанию
        config.setConnectionInitSql("SET TIME ZONE 'UTC'");
        return new RoleSwitchingDataSource(new HikariDataSource(config));
    }

    /**
     * HTTP-запросы обрабатывают потоки сервера, а роль привязана к потоку теста, поэтому без этого фильтра
     * чтения REST-слоя шли бы суперпользователем. Фильтр принимает {@code tc_query} на время запроса.
     */
    @Bean
    FilterRegistrationBean<OncePerRequestFilter> queryRoleFilter() {
        OncePerRequestFilter filter = new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                TestRoles.asQuery();
                try {
                    chain.doFilter(request, response);
                } finally {
                    TestRoles.clear();
                }
            }
        };
        FilterRegistrationBean<OncePerRequestFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }
}
