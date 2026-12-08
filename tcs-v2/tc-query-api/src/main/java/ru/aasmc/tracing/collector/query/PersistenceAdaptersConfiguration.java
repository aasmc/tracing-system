package ru.aasmc.tracing.collector.query;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.aasmc.tracing.collector.persistence.JdbcAnalyticsWidgetRepository;
import ru.aasmc.tracing.collector.persistence.JdbcImportantOperationRepository;
import ru.aasmc.tracing.collector.persistence.JdbcImportantRuleRepository;
import ru.aasmc.tracing.collector.persistence.JdbcImportantTraceAttributeLinks;
import ru.aasmc.tracing.collector.persistence.JdbcImportantTraceMetadataRepository;
import ru.aasmc.tracing.collector.persistence.JdbcImportantTraceReader;
import ru.aasmc.tracing.collector.persistence.JdbcImportantTraceSearchRepository;
import ru.aasmc.tracing.collector.persistence.JdbcImportantTraceSummaryRepository;
import ru.aasmc.tracing.collector.persistence.JdbcOperationProjectionRepository;
import ru.aasmc.tracing.collector.persistence.JdbcRuntimeSettingsRevisionRepository;
import ru.aasmc.tracing.collector.persistence.RoutingTraceAttributeLinks;
import ru.aasmc.tracing.collector.persistence.RoutingTraceReader;
import ru.aasmc.tracing.collector.persistence.RoutingTraceSummaryRepository;

/**
 * Регистрирует JDBC-адаптеры important, settings и operations. Ordinary readers и trace analytics находятся в
 * {@link OpenSearchAdaptersConfiguration}. Регистрация явная, а не сканированием пакета персистентности: на тестовом
 * classpath рядом лежит тестовый модуль персистентности со своим приложением, и сканирование подхватило бы его.
 */
@Configuration(proxyBeanMethods = false)
@Import({
    JdbcImportantTraceReader.class,
    RoutingTraceReader.class,
    JdbcImportantTraceSummaryRepository.class,
    RoutingTraceSummaryRepository.class,
    JdbcImportantTraceMetadataRepository.class,
    JdbcImportantTraceSearchRepository.class,
    JdbcAnalyticsWidgetRepository.class,
    JdbcImportantOperationRepository.class,
    JdbcImportantRuleRepository.class,
    JdbcRuntimeSettingsRevisionRepository.class,
    JdbcImportantTraceAttributeLinks.class,
    RoutingTraceAttributeLinks.class,
    JdbcOperationProjectionRepository.class
})
class PersistenceAdaptersConfiguration {}
