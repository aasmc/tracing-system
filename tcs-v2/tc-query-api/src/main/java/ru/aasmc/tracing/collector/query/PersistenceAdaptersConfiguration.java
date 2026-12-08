package ru.aasmc.tracing.collector.query;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.aasmc.tracing.collector.persistence.JdbcImportantOperationRepository;
import ru.aasmc.tracing.collector.persistence.JdbcOperationProjectionRepository;
import ru.aasmc.tracing.collector.persistence.RoutingTraceAttributeLinks;
import ru.aasmc.tracing.collector.persistence.RoutingTraceReader;
import ru.aasmc.tracing.collector.persistence.RoutingTraceSummaryRepository;

/**
 * Регистрирует JDBC-адаптеры operations до Phase6. Ordinary/important readers, analytics и settings находятся в
 * {@link OpenSearchAdaptersConfiguration}. Регистрация явная, а не сканированием пакета персистентности: на тестовом
 * classpath рядом лежит тестовый модуль персистентности со своим приложением, и сканирование подхватило бы его.
 */
@Configuration(proxyBeanMethods = false)
@Import({
    RoutingTraceReader.class,
    RoutingTraceSummaryRepository.class,
    JdbcImportantOperationRepository.class,
    RoutingTraceAttributeLinks.class,
    JdbcOperationProjectionRepository.class
})
class PersistenceAdaptersConfiguration {}
