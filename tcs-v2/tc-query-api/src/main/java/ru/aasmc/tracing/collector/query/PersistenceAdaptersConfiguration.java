package ru.aasmc.tracing.collector.query;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.aasmc.tracing.collector.persistence.JdbcAttributeKeyRepository;
import ru.aasmc.tracing.collector.persistence.JdbcAttributeSearchRepository;
import ru.aasmc.tracing.collector.persistence.JdbcTraceAttributeLinks;
import ru.aasmc.tracing.collector.persistence.JdbcTraceReader;
import ru.aasmc.tracing.collector.persistence.JdbcTraceSummaryRepository;

/**
 * Регистрирует читающие JDBC-адаптеры персистентности. Регистрация явная, а не сканированием пакета
 * персистентности: на тестовом classpath рядом лежит тестовый модуль персистентности со своим приложением, и
 * сканирование подхватило бы его. Пишущие адаптеры модулю чтения не нужны; тесты регистрируют их отдельно для
 * фикстур.
 */
@Configuration(proxyBeanMethods = false)
@Import({
    JdbcTraceReader.class,
    JdbcTraceSummaryRepository.class,
    JdbcAttributeSearchRepository.class,
    JdbcAttributeKeyRepository.class,
    JdbcTraceAttributeLinks.class
})
class PersistenceAdaptersConfiguration {}
