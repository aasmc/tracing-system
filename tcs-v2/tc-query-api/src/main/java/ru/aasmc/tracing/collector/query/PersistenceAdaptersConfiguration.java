package ru.aasmc.tracing.collector.query;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.aasmc.tracing.collector.persistence.JdbcAnalyticsWidgetRepository;
import ru.aasmc.tracing.collector.persistence.JdbcImportantOperationRepository;
import ru.aasmc.tracing.collector.persistence.JdbcImportantRuleRepository;
import ru.aasmc.tracing.collector.persistence.JdbcOperationProjectionRepository;
import ru.aasmc.tracing.collector.persistence.JdbcRuntimeSettingsRevisionRepository;
import ru.aasmc.tracing.collector.persistence.RoutingTraceAttributeLinks;
import ru.aasmc.tracing.collector.persistence.RoutingTraceReader;
import ru.aasmc.tracing.collector.persistence.RoutingTraceSummaryRepository;

/**
 * Регистрирует JDBC-адаптеры settings и operations. Ordinary/important readers и trace analytics находятся в
 * {@link OpenSearchAdaptersConfiguration}. Регистрация явная, а не сканированием пакета персистентности: на тестовом
 * classpath рядом лежит тестовый модуль персистентности со своим приложением, и сканирование подхватило бы его.
 */
@Configuration(proxyBeanMethods = false)
@Import({
    RoutingTraceReader.class,
    RoutingTraceSummaryRepository.class,
    JdbcAnalyticsWidgetRepository.class,
    JdbcImportantOperationRepository.class,
    JdbcImportantRuleRepository.class,
    JdbcRuntimeSettingsRevisionRepository.class,
    RoutingTraceAttributeLinks.class,
    JdbcOperationProjectionRepository.class
})
class PersistenceAdaptersConfiguration {}
