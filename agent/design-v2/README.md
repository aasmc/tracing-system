# Trace Collector System v2 (TCS v2) — проектная документация

Вторая версия проекта. Первая версия сохранена в [../design-v1](../design-v1/README.md).

## Краткое описание v2

1. Стартер отправляет **обычный OTLP** вместо собственного JSON `TraceMessage`.
2. Бэкенд остаётся простым:
   1. он принимает трейсы;
   2. хранит обычные трейсы **один час**, а соответствующие настраиваемым правилам важные трейсы — до отдельного `expiresAt`;
   3. предоставляет запросы к ним,
   4. по **trace id**, **span id** или **пользовательским атрибутам**, добавленным с помощью `@TraceAttribute`;
   5. он **объединяет трейсы одной бизнес-операции** в фоновой сохраняемой проекции и предоставляет настраиваемую аналитику по индексируемым атрибутам;
   6. обогащение отсутствует;
   7. механизм аннотаций расширен **`@TraceAttributes`**, чтобы один метод мог добавлять несколько атрибутов;
   8. единственным хранилищем является **OpenSearch**; JDBC, Liquibase и PostgreSQL удалены.

## Документы (рекомендуемый порядок чтения)

| № | Документ | Содержание |
|---|---|---|
| 01 | [Обзор технологий](01-technology-overview.md) | Модель данных и кодировки OTLP, путь экспорта OpenTelemetry Java SDK в Boot 4.1 (`TraceRequestMarshaler`), OTLP поверх Kafka в Collector (`kafkaexporter`, `kafkareceiver`), декодирование с помощью `opentelemetry-proto`, механизмы Spring, лежащие в основе `@TraceAttributes`, уроки, заимствованные у Tempo/Jaeger |
| 02 | [Высокоуровневый проект](02-high-level-design.md) | Область применения, контейнеры C4, потоки OTLP/Kafka, OpenSearch-only границы MVP, компоненты и эксплуатационные ограничения |
| 03 | [Низкоуровневый проект](03-low-level-design.md) | Стартер, `tc-ingester`, `tc-query-api`, `tc-opensearch` и `tc-opensearch-migrator`, `tc-ui`, Bulk/PIT/CAS, структура Maven и тестирование |
| 04 | [Проект хранения](04-storage-design.md) | Versioned OpenSearch templates и concrete receivedAt buckets, deterministic create/Bulk, PIT, CAS/fencing, проекции операций, настройки и important cleanup |
| 05 | [Доменная модель](05-domain-model.md) | Единый язык, контексты, объекты-значения (идентификаторы, атрибуты, `RetentionWindow`, `SearchableKeys`), `TraceSummary`, `OperationLinker` с его портом, отображение OTLP → домен → документ OpenSearch |
| 06 | [Варианты использования](06-use-cases.md) | UC-01…UC-12 с проработанным примером IdP, образцы запросов/ответов, трассируемость |
| 07 | [Диаграммы последовательности](07-sequence-diagrams.md) | SD-00…SD-11 |
| 08 | [ER-диаграммы](08-er-diagrams.md) | Логическая модель документов OpenSearch, связи индексов, deterministic IDs, buckets и retention |
| 09 | [План реализации](09-implementation-plan.md) | TDD-план: сброс кодовой базы v1, стартер v2, домен, данные, приложение, обмен сообщениями, REST, UI, E2E; идентификаторы тестов и трассируемость вариантов использования |
| 10 | [Аналитика и важные трейсы](10-analytics-and-important-traces-plan.md) | План дашборда по индексируемым атрибутам, проекции бизнес-операций, настраиваемых правил важности, отдельного retention и экранов администратора |
| 11 | [Первоначальное внедрение OpenSearch](11-opensearch-migration-plan.md) | Пошаговый план внедрения OpenSearch с пустого хранилища, без переноса PostgreSQL-данных: схема, Bulk/CAS/PIT, точный поиск и аналитика, тесты, эксплуатация |

## Краткий обзор проекта

- **Формат передачи.** Каждая запись Kafka в `otlp-traces` представляет собой OTLP/protobuf `ExportTraceServiceRequest` для спанов **одного трейса** (ключ = trace id, 32 шестнадцатеричных символа в нижнем регистре). Она создаётся собственным `TraceRequestMarshaler` SDK, поэтому побайтово совпадает с тем, что отправил бы OTLP-экспортёр, и OTel Collector `kafkareceiver` может читать топик как есть.
- **Searchable-атрибуты без конфигурации бэкенда.** Стартер добавляет по одному заголовку `tcs-searchable-attribute` на каждый searchable-ключ, присутствующий в записи: ключи, заданные `@TraceAttribute`, поля baggage tag и настроенные ключи. Инжестор индексирует именно эти ключи (плюс необязательные настроенные ключи для других производителей).
- **`@TraceAttributes`.** `@TraceAttribute` имеет аннотацию `@Repeatable`; элемент контейнера — `value` (требование Java к repeatable-контейнерам), поэтому работают как `@TraceAttributes({…})`, так и повторяющиеся `@TraceAttribute`. SpEL видит возвращаемое значение как root, а также `#result`, аргументы по имени (`#clientId`), `#p0`/`#a0` и `#args`. Значения сохраняют свой тип (string, boolean, long, double).
- **Путь записи.** Пакетный слушатель `tc-ingester` → декодирование и валидация → deterministic create/Bulk в concrete OpenSearch indices для resource/span/attribute, important copies и operation work → фиксация смещений только после полного подтверждённого успеха. Дубль 409 принимается только после realtime GET и совпадения `content_hash`; повтор после частичного Bulk восстанавливает пакет без распределённой транзакции. Недекодируемые записи попадают в `otlp-traces.dlq`.
- **Retention.** Обычные `span`, `attribute` и `resource` разбиваются по `receivedAt` на concrete UTC buckets по 10 минут; read aliases объединяют живые buckets. Maintenance создаёт покрытие заранее, удаляет истёкшие indices из aliases и затем сами indices под lease/fencing. Важные трейсы хранятся в permanent important indices и удаляются по своему `expiresAt` через registry `DELETING` и per-trace token.
- **Запросы.** Трейс по id, спан по id, AND-поиск по searchable-атрибутам с keyset-пагинацией, searchable-ключи для автодополнения. Один бизнес-запрос использует короткоживущий PIT и отклоняет timeout/partial shards; PIT не попадает в публичный cursor. Маршрутизация чтения открывает важный трейс после обычного expiry.
- **Бизнес-операции и аналитика.** Определения задаются конфигурацией (`idp.login` = [`idp.auth_session_id`, `oauth.authorization_code`]). Projector сохраняет документы операций, checkpoint и pending work; merge выбирает наименьший UUID, оставляет `mergedInto` tombstones и использует CAS/fencing. Аналитика выполняет точные OpenSearch-агрегаты без приближённой cardinality; актуальность обозначена `dataAsOf`.
- **Развёртываемые компоненты.** `tc-ingester`, `tc-query-api`, `tc-opensearch-migrator` (job), `tc-ui` (React) и один узел OpenSearch. Удалено из v1: enricher, control plane, maintenance service, уровень digest. Модули `tc-schema-changelog` и `tc-schema-migrator` удалены в Task 8.1.
- **Граница MVP.** Один узел OpenSearch, один primary shard и ноль replicas на индекс. Реализация начинается с пустого хранилища: PostgreSQL data migration, dual write, shadow consumer и reverse export отсутствуют. Старые PostgreSQL volumes/backups не читаются и не удаляются. HA, sharding, production sizing/TLS/RBAC и snapshot restore отложены.

## Текущая проверка и границы ёмкости

Task 8.1 принят на commit `00f2a07`: TCS **513 тестов**, demo **12**, Python **25**, UI **74**. Это функциональная приёмка одноузлового MVP, а не измерение предельной ёмкости. Профиль M, production sizing, HA и snapshot restore не проверялись и не заявляются как завершённые. Исторические расчёты PostgreSQL сохранены только в старых планах и отчётах и не описывают текущий backend.

## Проверенные факты (2026-11-28)

Spring Boot 4.1 управляет OpenTelemetry Java 1.62.0, чей `opentelemetry-exporter-otlp-common` содержит `TraceRequestMarshaler.create(Collection<SpanData>)` и `Marshaler.writeBinaryTo(OutputStream)` (проверено в jar). Collector-contrib v0.166.0: `kafkaexporter`/`kafkareceiver` имеют кодировку по умолчанию `otlp_proto`, топик по умолчанию `otlp_spans`, а `partition_traces_by_id` задаёт trace id как ключ записей. Последняя версия `opentelemetry-proto` — 1.11.1-alpha. Источники приведены в 01 §7.
