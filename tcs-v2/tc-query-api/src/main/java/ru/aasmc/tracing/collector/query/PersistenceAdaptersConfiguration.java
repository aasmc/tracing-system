package ru.aasmc.tracing.collector.query;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.aasmc.tracing.collector.persistence.RoutingTraceAttributeLinks;
import ru.aasmc.tracing.collector.persistence.RoutingTraceReader;
import ru.aasmc.tracing.collector.persistence.RoutingTraceSummaryRepository;

/**
 * Регистрирует только routing-адаптеры между ordinary/important OpenSearch readers. Operation work/projection,
 * important operations и analytics целиком находятся в {@link OpenSearchAdaptersConfiguration}, JDBC boundary нет.
 */
@Configuration(proxyBeanMethods = false)
@Import({RoutingTraceReader.class, RoutingTraceSummaryRepository.class, RoutingTraceAttributeLinks.class})
class PersistenceAdaptersConfiguration {}
