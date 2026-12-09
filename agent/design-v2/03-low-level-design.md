# 03 — TCS v2: низкоуровневый проект

**Связанные документы:** [01 Технологии](01-technology-overview.md) · [02 Высокоуровневый проект](02-high-level-design.md) · [04 Хранение](04-storage-design.md) · [08 Модель документов](08-er-diagrams.md)

Документ соответствует реализации `00f2a07`. Общие правила: Java 25, Spring Boot 4.1.3, Jackson 3 (`tools.jackson.*`), immutable records на границах, UTC timestamps. JDBC/Liquibase/PostgreSQL в runtime и тестовом classpath отсутствуют.

## 1. `otlp-kafka-export-tracing-starter`

### 1.1 Поток

```text
@TraceAttribute(s) → TraceAttributeInterceptor → Span.current()
BatchSpanProcessor → KafkaSpanExporter → OtlpTraceRequestEncoder
→ KafkaTemplate<String, byte[]> → otlp-traces
```

- `OtlpKafkaTracingEnvironmentListener` отключает встроенный OTLP-экспортёр Boot и включает sampling 1.0 по умолчанию.
- `OtlpKafkaTracingAutoConfiguration` создаёт exporter, `SearchableAttributeKeys` и advisor.
- `OtlpTraceRequestEncoder` использует `TraceRequestMarshaler` управляемой Boot OpenTelemetry SDK и создаёт стандартный protobuf `ExportTraceServiceRequest`.
- `KafkaSpanExporter` отправляет одну запись на трейс за экспортный batch: key = trace ID в 32 lowercase hex, value = protobuf. Producer принадлежит exporter и закрывается им.
- Для каждого присутствующего searchable-ключа добавляется отдельный header `tcs-searchable-attribute`.
- `@TraceAttribute` повторяемая через `@TraceAttributes`; `TraceAttributeInterceptor` поддерживает аннотации класса/интерфейса, root result, `#result`, имена и позиции аргументов. Типы string/bool/long/double сохраняются.

Подробный контракт и настройки — в [starter README](../../tcs-v2/otlp-kafka-export-tracing-starter/README.md), OTLP — в [01](01-technology-overview.md).

## 2. `tc-ingester`

### 2.1 Приём Kafka

`OtlpRecordListener` получает batch с `AckMode.BATCH`, а `IngestService` выполняет:

1. декодирование `ExportTraceServiceRequest.parseFrom`;
2. валидацию trace/span IDs, времени и доменных ограничений;
3. выбор searchable-заголовков и дополнительных configured keys;
4. формирование rows/documents с общим `receivedAt`;
5. ordinary resources/spans/attributes;
6. important registry/copies при совпадении правил;
7. operation work request;
8. возврат результата listener для фиксации offsets.

`enable-auto-commit=false`, consumer group — `tc-ingester`. Недекодируемая запись отправляется в DLQ с исходными байтами и reason. Записи старше допустимого retention пропускаются как expired, а не записываются заново.

### 2.2 Ordinary write

`OpenSearchSpanBatchWriter` формирует операции по семействам и concrete indices. `OpenSearchBulkExecutor`:

- ограничивает sub-bulk по actions/bytes;
- сериализует NDJSON `create` с deterministic `_id` и routing;
- проверяет HTTP status, `errors`, каждый item и `_shards`;
- различает retriable/non-retriable failures и ограничивает backoff;
- принимает 409 только после realtime GET и совпадения `content_hash`;
- не включает refresh и не создаёт indices;
- повторяет пакет после частичного успеха без иллюзии транзакции.

Resource write cache ограничивает повторную запись неизменных ресурсов, но correctness replay обеспечивается natural IDs, а не кэшем.

### 2.3 Important write/backfill

`OpenSearchImportantTraceWriter` сохраняет registry и отдельные span/attribute/resource documents с deterministic IDs. Registry содержит `first_received_at`, `last_received_at`, `expires_at`, `has_errors`, `state` и nested rule snapshots.

`ImportantBackfill` при изменении правил проходит живые ordinary OpenSearch-спаны и создаёт отсутствующие important copies. Это не перенос исторических данных PostgreSQL и не shadow consumer.

### 2.4 Maintenance

`OpenSearchIndexMaintainer` создаёт ordinary buckets и reconciles aliases. Expired buckets удаляются целиком под lease; `leases.validate` предшествует каждому destructive действию. Late write в expired bucket получает ошибку, maintenance не воскрешает такой bucket.

`ImportantTraceMaintenance` использует отдельный lease: выполняет backfill chunk, expired cleanup и orphan resource cleanup. `OpenSearchImportantTraceMaintenanceRepository` переводит registry в `DELETING`, проверяет per-trace token, удаляет children и затем registry.

## 3. `tc-opensearch`

### 3.1 Клиент и provisioning

`OpenSearchProperties` и `OpenSearchClientConfiguration` проверяют URIs, credentials, trust store, hostname verification, timeouts и pool. `insecure=true` предназначен только для test/demo HTTP. Наличие TLS-настроек не является готовым production profile.

`OpenSearchSchemaProvisioner`:

- загружает 12 versioned JSON templates;
- запрещает auto-create;
- проверяет семантическую совместимость существующих templates/mappings/settings;
- создаёт 9 permanent indices;
- создаёт current/next ordinary buckets;
- атомарно применяет alias diff.

`IndexNames` вычисляет и строго разбирает `yyyyMMddtHHmmssz` UTC buckets. `OpenSearchIndexRepository` обеспечивает покрытие, aliases, canonical bucket list и delete.

Все templates задают один primary shard, ноль replicas, `_source`, strict root mapping, `date_nanos`, `best_compression`, request translog durability. Произвольный OTLP JSON имеет `dynamic:false`; schema fields имеют точные типы.

### 3.2 Чтение

`OpenSearchQueryExecutor` ограничивает число одновременных бизнес-запросов permits. `open()` создаёт PIT только на нужных aliases с `allow_partial_pit_creation=false`.

`OpenSearchReadSession`:

- добавляет PIT ID и keep_alive к каждому search;
- задаёт `allow_partial_search_results=false` и server timeout;
- требует точный total и полный shard success;
- отклоняет timeout и неподтверждённый `terminated_early`;
- удаляет PIT в `close()` и возвращает permit.

PIT ID не покидает адаптер. Realtime GET настроек, registry, lease и CAS не использует PIT.

### 3.3 Поиск и analytics

Адаптеры attribute search строят точные keyword-запросы и пересекают trace ID потоки по критериям. Composite cursors используют `after_key`; порядок trace ID unsigned descending. Повторяющиеся критерии дедуплицируются. `TraceSummaryRepository` и routing adapters собирают сводки без отдельного summary document.

Analytics repositories используют точные filters/aggs для traces/operations, multi-value groups и autocomplete. Приближённая cardinality не используется. Overflow определяется запросом 21 группы с публичным лимитом 20.

### 3.4 Операции, настройки и lease

`OpenSearchOperationProjectionRepository` выполняет Java merge в минимальный UUID, записывает winner CAS, оставляет loser `mergedInto`, ограниченно повторяет conflict и поддерживает generation/checkpoint. `OpenSearchOperationWorkRequestRepository` хранит request/processed versions и CAS completion.

`OpenSearchSettingsStore` и repositories хранят виджеты/правила как отдельные документы с nested criteria и собственной domain `version`. Update/delete проходят optimistic version/CAS по ней и `_seq_no/_primary_term`. Отдельной глобальной revision нет: `ImportantRulesCache` загружает полный bounded PIT snapshot правил на каждый ingest batch.

`OpenSearchLeaseRepository` выдаёт owner lease с монотонным fencing token для projection, ordinary maintenance и important maintenance.

## 4. `tc-opensearch-migrator`

`OpenSearchMigratorApplication` — короткоживущее non-web Boot-задание. Оно создаёт контекст, вызывает `provision()` один раз и закрывает контекст/transport через try-with-resources. Исключение не подавляется и приводит к nonzero exit.

`OpenSearchMigratorProperties` задаёт lowercase schema prefix (`tc` по умолчанию). Compose передаёт `TCS_OPENSEARCH_URIS`, insecure demo mode, bucket width 10 минут и search refresh 100 мс.

Это единственный provisioning job. `tc-schema-changelog` и `tc-schema-migrator` удалены; Liquibase не выполняется.

## 5. `tc-query-api`

### 5.1 Основные сервисы

- `TraceAssemblerImpl` маршрутизирует ordinary/important reads, собирает spans/resources/summary и matched rules.
- `AttributeSearchImpl` проверяет критерии, retention window, limit/cursor и формирует страницы.
- `ImportantTraceService` добавляет registry expiry, rule/errorsOnly и important metadata.
- `BusinessOperationServiceImpl` читает сохранённую проекцию, разрешает tombstones, пропускает отсутствующие members и выставляет `partial`/`dataAsOf`.
- `OperationProjector` обрабатывает pending work, связывает операции и сохраняет checkpoints.
- `ImportantOperationService` читает страницы операций с живыми important members.
- `AnalyticsService` выполняет виджеты и autocomplete, возвращая `dataAsOf`, warnings и groups overflow.
- Settings services выполняют CRUD и optimistic versions; `OpenSearchQueryExceptionHandler` преобразует ошибки в ProblemDetail.

Публичный API не изменён: `/traces`, `/spans`, `/attribute-keys`, `/business-operation-definitions`, `/business-operations`, `/analytics`, `/important-traces`, `/important-operations`, `/analytics/widgets`, `/important-rules`. Каноническая схема — [OpenAPI](../../tcs-v2/tc-query-api/src/main/resources/openapi/tc-query-api.openapi.yaml).

### 5.2 Безопасность

`SecurityConfiguration` требует `tcs.read` для API и `tcs.admin` для mutations. Health открыт; prometheus ограничен configured CIDRs. UI получает JWT через Authorization Code + PKCE, API проверяет issuer/JWKS/audience.

## 6. `tc-ui`

React/TypeScript SPA содержит поиск, waterfall, operation timeline, analytics, important и settings. OpenAPI types генерируются из YAML. UI не обращается к OpenSearch напрямую и не заменяет серверную авторизацию.

На operation timeline duration вычисляется из фактических спанов; миллисекунды отображаются корректно. Пустой/нулевой интервал показывает `0 нс` без NaN. `dataAsOf` помогает отличить NRT/projector lag от пустого результата.

## 7. Maven и тестирование

Текущие modules: `tc-domain`, `tc-persistence`, `tc-opensearch`, `tc-test-infra`, `otlp-kafka-export-tracing-starter`, `tc-opensearch-migrator`, `tc-ingester`, `tc-query-api`. `tc-ui` собирается npm внутри `tcs-v2/tc-ui`.

```bash
cd tcs-v2
mvn verify
mvn spotless:apply
```

`tc-domain` использует обычные JUnit tests; остальные modules — полноконтекстные `*IT`. Testcontainers поднимает Kafka `4.2.2` и один OpenSearch `3.10.1`; security plugin отключён только в тесте. Внешний HTTP заменяется WireMock. Golden storage/API fixtures проверяют поведение адаптеров и публичный JSON.

Принятый Task 8.1: TCS **513**, demo **12**, Python **25**, UI **74**. HA, performance, production TLS/RBAC и snapshot restore не входят в эту проверку.
