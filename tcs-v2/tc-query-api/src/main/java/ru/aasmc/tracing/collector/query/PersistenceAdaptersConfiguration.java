package ru.aasmc.tracing.collector.query;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.aasmc.tracing.collector.persistence.JdbcAnalyticsRepository;
import ru.aasmc.tracing.collector.persistence.JdbcAnalyticsWidgetRepository;
import ru.aasmc.tracing.collector.persistence.JdbcAttributeKeyRepository;
import ru.aasmc.tracing.collector.persistence.JdbcAttributeSearchRepository;
import ru.aasmc.tracing.collector.persistence.JdbcImportantOperationRepository;
import ru.aasmc.tracing.collector.persistence.JdbcImportantRuleRepository;
import ru.aasmc.tracing.collector.persistence.JdbcImportantTraceAttributeLinks;
import ru.aasmc.tracing.collector.persistence.JdbcImportantTraceMetadataRepository;
import ru.aasmc.tracing.collector.persistence.JdbcImportantTraceReader;
import ru.aasmc.tracing.collector.persistence.JdbcImportantTraceSearchRepository;
import ru.aasmc.tracing.collector.persistence.JdbcImportantTraceSummaryRepository;
import ru.aasmc.tracing.collector.persistence.JdbcOperationProjectionRepository;
import ru.aasmc.tracing.collector.persistence.JdbcOperationWorkRequestRepository;
import ru.aasmc.tracing.collector.persistence.JdbcRuntimeSettingsRevisionRepository;
import ru.aasmc.tracing.collector.persistence.JdbcTraceAttributeLinks;
import ru.aasmc.tracing.collector.persistence.JdbcTraceReader;
import ru.aasmc.tracing.collector.persistence.JdbcTraceSummaryRepository;
import ru.aasmc.tracing.collector.persistence.RoutingTraceAttributeLinks;
import ru.aasmc.tracing.collector.persistence.RoutingTraceReader;
import ru.aasmc.tracing.collector.persistence.RoutingTraceSummaryRepository;

/**
 * Регистрирует JDBC-адаптеры чтения и изменения глобальных настроек. Регистрация явная, а не сканированием пакета
 * персистентности: на тестовом classpath рядом лежит тестовый модуль персистентности со своим приложением, и
 * сканирование подхватило бы его. Адаптеры ingest-фикстур по-прежнему регистрируются только тестами.
 */
@Configuration(proxyBeanMethods = false)
@Import({
    JdbcTraceReader.class,
    JdbcImportantTraceReader.class,
    RoutingTraceReader.class,
    JdbcTraceSummaryRepository.class,
    JdbcImportantTraceSummaryRepository.class,
    RoutingTraceSummaryRepository.class,
    JdbcImportantTraceMetadataRepository.class,
    JdbcImportantTraceSearchRepository.class,
    JdbcAttributeSearchRepository.class,
    JdbcAttributeKeyRepository.class,
    JdbcAnalyticsRepository.class,
    JdbcAnalyticsWidgetRepository.class,
    JdbcImportantOperationRepository.class,
    JdbcImportantRuleRepository.class,
    JdbcRuntimeSettingsRevisionRepository.class,
    JdbcTraceAttributeLinks.class,
    JdbcImportantTraceAttributeLinks.class,
    RoutingTraceAttributeLinks.class,
    JdbcOperationProjectionRepository.class,
    JdbcOperationWorkRequestRepository.class
})
class PersistenceAdaptersConfiguration {}
