# 12 — Гибридное внедрение OpenSearch: Data Prepper для сырых трейсов и PostgreSQL для правил

**Дата:** 2026-12-07  
**Статус:** предложенный план; реализация не начата.  
**Связь с другими планами:** это альтернатива [11 — первоначальному внедрению OpenSearch](11-opensearch-migration-plan.md), а не дополнительный параллельный backend. До успешного Phase 0 план 11 остаётся резервным путём; одновременно реализовывать оба варианта не требуется. Базовые функциональные контракты берутся из [02](02-high-level-design.md) и [10](10-analytics-and-important-traces-plan.md).

---

## 1. Итоговое решение

Построить TCS как гибридную систему:

1. **OpenTelemetry Collector** читает стандартный OTLP/protobuf из `otlp-traces` отдельной consumer group и экспортирует трейсы в Data Prepper.
2. **Data Prepper** выполняет стандартную подготовку и запись **всех сырых спанов, ресурсов, атрибутов, событий и связей** в OpenSearch.
3. **PostgreSQL** остаётся control-plane БД: правила важности, аналитические виджеты, их критерии, версии и `runtime_settings_revision`.
4. **OpenSearch** дополнительно хранит производные runtime-данные: important registry/copies, operation projection, work requests, checkpoints и leases.
5. **Собственный backend** сохраняет текущие REST API и React UI, выполняет точный поиск и аналитику, классифицирует важные трейсы и строит бизнес-операции.
6. Прикладной `tc-ingester` продолжает читать тот же Kafka-топик **отдельной consumer group**, декодирует записи, публикует DLQ и создаёт durable work requests. Он больше не пишет ordinary span/resource/attribute rows в PostgreSQL.

```text
                                  ┌────────────────────────────┐
                                  │ PostgreSQL                 │
                                  │ rules/widgets/revision     │
                                  └─────────────▲──────────────┘
                                                │ control plane
Kafka otlp-traces                               │
 ├─ group: tc-raw-collector                     │
 │    └─ OTel Collector → Data Prepper ─────────┼─→ raw spans in OpenSearch
 │                                                │
 └─ group: tc-domain-ingester                     │
      └─ decoder/DLQ → durable work requests ─────┤
                           ┌──────────────────────┴───────────────┐
                           │ OpenSearch                           │
                           │ raw-span buckets                     │
                           │ important registry/spans/resources   │
                           │ operation/work/checkpoint/lease      │
                           └──────────────▲───────────────────────┘
                                          │
                           important + operation projectors
                                          │
                                  tc-query-api / tc-ui
```

Главный принцип: **Data Prepper — владелец raw-схемы и ordinary-записи, но не владелец прикладной логики TCS**. Правила и операции не переносятся в YAML/Painless/Data Prepper plugins.

---

## 2. Область, допущения и критерии успеха

### 2.1 Сохраняемые контракты

- Формат записи Kafka, ключ trace ID, OTLP/protobuf и searchable-заголовки стартера не меняются.
- Публичные URL, JSON, HTTP-статусы, cursor, optimistic version настроек, OIDC scopes и OpenAPI остаются совместимыми.
- Трейс по ID содержит полный набор спанов, resource, scope, атрибуты, events и links независимо от физической raw-схемы Data Prepper.
- AND критериев действует **по трейсу**, включая значения на разных спанах; keyset-порядок остаётся `trace_id DESC`.
- Повтор Kafka не создаёт логических дублей и не увеличивает аналитические счётчики.
- Обычный retention остаётся привязанным к Kafka `received_at`; время приёма нельзя молча заменить на `now()` Data Prepper или `startTime` спана.
- Важный трейс сохраняет исходные `firstReceivedAt`, `expiresAt` и снимки правил; поздний спан и повтор записи не продлевают срок.
- Бизнес-операции сохраняют merge наименьшим UUID, отсутствие дублей members/correlations, `partial` и `dataAsOf`.
- Аналитические счётчики точные; `cardinality`, непроверенные `terms` и частичные shard-ответы запрещены.
- Настройки остаются транзакционными в PostgreSQL. Изменение виджета не влияет на правила; изменение retention не пересчитывает старые `expiresAt`.

### 2.2 Сознательно допустимые отличия от текущей PostgreSQL-реализации

- Raw-документы используют версионированную схему Data Prepper, а не физические `tc.span`, `tc.trace_attribute`, `tc.resource`.
- Raw-запись и прикладная обработка выполняются двумя независимыми consumer group. Между ними нет распределённой транзакции.
- Important classification становится eventually consistent: сначала durable work request, затем видимость raw-фрагмента, затем important copy. Обычный трейс в этот интервал остаётся доступен через raw-индекс.
- Поиск OpenSearch остаётся near-real-time; `refresh=true` на каждом пакете запрещён.
- Projector использует CAS/PIT вместо PostgreSQL `REPEATABLE READ` и advisory locks.
- Стандартные OpenSearch Dashboards Trace Analytics могут быть добавлены как дополнительный read-only UI, но не заменяют существующий `tc-ui` и не являются gate функционального паритета.

### 2.3 Допущения плана

- MVP — функциональное демо на одном OpenSearch, `number_of_shards=1`, `number_of_replicas=0`; production-HA и нагрузочные проверки отложены, как и в плане 11.
- Первое развёртывание начинается с пустых raw/derived OpenSearch-индексов и заново созданных PostgreSQL-настроек. Перенос старых спанов, important-данных, операций и настроек не входит.
- PostgreSQL не удаляется. Удаляются только ordinary/derived trace-таблицы и JDBC-адаптеры после полной приёмки; settings-схема и Liquibase остаются.
- Существующие исторические таблицы и volumes не очищаются и не изменяются destructive-миграцией этим планом.
- Определения бизнес-операций остаются существующей статической конфигурацией `BusinessOperationProperties`; перенос их CRUD в PostgreSQL — отдельное требование и в этот план не входит.
- Все версии Collector, Data Prepper, OpenSearch и Java client фиксируются точными номерами. Плавающий `latest` запрещён.
- Существующий `CollectorCompatibilityE2EIT` с Collector `0.166.0` — отправная точка, а не окончательный выбор версии. Phase 0 проверяет актуальные совместимые стабильные версии и фиксирует их.
- Собственные Data Prepper plugins для бизнес-логики не создаются. Если стандартная конфигурация не может сохранить обязательные контракты, результат Phase 0 — **NO-GO**, а не скрытое ослабление требований.

### 2.4 Go/No-Go

Гибридное развёртывание готово только при одновременном выполнении:

- Полный golden REST/UI contract проходит на данных, реально прошедших Kafka → Collector → Data Prepper → OpenSearch.
- Round-trip атрибутов сохраняет исходные ключи и типы string/bool/int64/double/array/kvlist/bytes, включая `NaN` и бесконечности по действующему доменному контракту.
- В raw-документе доступны стабильные `traceId`, `spanId`, `received_at`, `startTime`, `endTime`, resource и scope, необходимые query/domain адаптерам.
- Повтор и replay после rollover не создают дублей в API; конфликт одинакового document ID с другим payload не считается успешным дублем.
- Ни Collector, ни Data Prepper не подтверждают окончательную обработку раньше принятого durability boundary; сценарии kill/restart и частичного Bulk не дают скрытых потерь.
- Недекодируемая Kafka-запись попадает в существующий `otlp-traces.dlq` с исходными байтами и не блокирует raw consumer group бесконечно.
- Important/projector никогда не считают работу обработанной, пока все ожидаемые raw-фрагменты захваченной версии не видимы.
- Поздний спан, bridge-трейс, backfill нового правила и cleanup проходят на двух независимых конвейерах без зависших work requests.
- PostgreSQL содержит только control-plane данные; недоступность PostgreSQL не останавливает raw ingest, но останавливает новую классификацию без потери durable work.
- Нагрузочный профиль M и production-HA проверяются отдельно перед production, а не объявляются доказанными этим MVP.

---

## 3. Распределение данных

### 3.1 PostgreSQL — только control plane

| Данные | Существующий источник | Решение |
|---|---|---|
| `important_rule` + criteria | `003-analytics-and-important-traces.sql` | Сохранить в PostgreSQL |
| `analytics_widget` + criteria | `003-analytics-and-important-traces.sql` | Сохранить в PostgreSQL |
| `runtime_settings_revision` | `003-analytics-and-important-traces.sql` | Сохранить как транзакционную ревизию настроек |
| Business operation definitions | `BusinessOperationProperties` | Оставить конфигурацией, не переносить в этом плане |
| Ordinary/important spans, attributes, resources | JDBC trace tables | Не использовать в новом развёртывании |
| Operations/work/checkpoints | JDBC projection tables | Перенести в OpenSearch |

### 3.2 OpenSearch — raw и runtime state

| Индекс/alias | Владелец записи | Назначение |
|---|---|---|
| `tc-raw-span-v1-*` / `tc-raw-span-read-v1` | Data Prepper | Полные сырые спаны и исходные атрибуты |
| `tc-important-span-v1` | TCS important writer | Полная долговременная копия спанов |
| `tc-important-attribute-v1` | TCS important writer | Поисковые значения важного трейса |
| `tc-important-resource-v1` | TCS important writer | Ресурсы важных трейсов |
| `tc-important-registry-v1` | TCS important writer | Expiry, rule snapshots, состояние cleanup |
| `tc-operation-v1` | TCS operation projector | Версионная проекция операции и tombstones |
| `tc-operation-work-v1` | TCS domain ingester/projectors | Ожидаемые raw-фрагменты и две фазы обработки |
| `tc-operation-checkpoint-v1` | TCS operation projector | Definition fingerprint/generation |
| `tc-lease-v1` | TCS maintenance/projectors | Lease и fencing token |

`tc-settings-v1` из заготовки плана 11 в гибридном варианте не используется. Обычные `tc-span-v1-*`, `tc-attribute-v1-*`, `tc-resource-v1-*` также не создаются: их заменяет raw-схема Data Prepper.

---

## 4. Ключевые архитектурные решения

### ADR-DP-01 — Единственный владелец ordinary raw-записи

Ordinary raw-спаны пишет только Data Prepper. `tc-ingester` не выполняет shadow/dual write тех же документов. Две consumer group нужны не для двойной записи, а для разделения transport и domain responsibilities.

Raw document ID обязан включать стабильную Kafka-идентичность фрагмента, как минимум `traceId`, `spanId`, `receivedAt`; повтор после index rollover не должен попасть в другой логический документ. Sink использует `create` либо доказанный эквивалент с проверкой содержимого конфликта. Слепой `index` overwrite запрещён.

### ADR-DP-02 — Raw-схема версионируется и скрывается за собственным codec

Backend не разбрасывает имена полей Data Prepper по query services. Отдельный `RawSpanCodec` преобразует конкретную версию raw `_source` в существующие `SpanRow`, `AttributeRow`, `ResourceRow` либо эквивалентные read DTO.

Phase 0 сравнивает `output_format=otel` и `output_format=opensearch`. Выбирается вариант, который доказанно сохраняет обратимость ключей и типов. Если стандартный OpenSearch-формат необратимо меняет имена (`@`/flattening), его нельзя принять только ради совместимости Dashboards.

Изменение major-версии Data Prepper/raw template требует нового codec contract и read alias; старые документы молча не интерпретируются новой схемой.

### ADR-DP-03 — PostgreSQL revision остаётся источником снимка правил

Существующие `JdbcImportantRuleRepository`, `JdbcAnalyticsWidgetRepository`, `JdbcRuntimeSettingsRevisionRepository`, CRUD services и optimistic locking сохраняются.

`ImportantRulesCache` по-прежнему получает immutable snapshot целиком для одной работы. Revision изменяется в той же PostgreSQL-транзакции, что и правило. В OpenSearch не создаётся вторая копия settings и вторая revision.

При недоступности PostgreSQL important processor не использует бесконечно устаревший snapshot как нижестоящее хранилище: он оставляет работу pending и повторяет чтение. Raw ingest при этом продолжается.

### ADR-DP-04 — Durable work request вместо межконвейерной транзакции

Domain ingester обрабатывает каждый Kafka poll, строит текущий `IngestBatch`, но вместо ordinary writer публикует/обновляет work request по trace ID. Work request содержит:

- монотонный `request_version`;
- `last_requested_at`;
- bounded-набор ожидаемых `(spanId, receivedAt)` всех принятых фрагментов, необходимых для захваченной версии;
- `pending_important` / `pending_operations`;
- `important_processed_version` / `operation_processed_version`;
- fencing token и технические поля схемы.

Размер набора ограничивается существующими `max.poll.records` и максимальным числом спанов записи. Документ не может расти бесконечно: при превышении байтового лимита работа разбивается на детерминированные fragment-work документы, а не обрезается.

Offset domain group фиксируется только после полного подтверждения work request. Important и operation projectors независимо отмечают **захваченную** версию; concurrent ingest увеличивает версию, поэтому новая работа не теряется.

### ADR-DP-05 — Raw visibility barrier обязателен перед derived processing

Независимые consumer group могут обработать одну запись в разном порядке. Поэтому projector не вправе считать отсутствие raw-спанов пустым трейсом.

Перед обработкой захваченной work version `RawSpanVisibility` проверяет, что все ожидаемые `(spanId, receivedAt)` этой версии присутствуют в raw-индексе. Проверка пагинируется и не использует неограниченный `terms`. До полного совпадения:

- important copy не завершается;
- `OperationLinker` не запускается;
- processed version не продвигается;
- offset work request не удаляется;
- применяется bounded backoff с наблюдаемыми метриками ожидания.

Если raw sink отклонил документ, работа остаётся pending и создаёт alert. Это предпочтительнее молчаливо неполной important/operation projection.

### ADR-DP-06 — Important processing выполняется после видимости полного raw-следа

Для захваченной work version important processor:

1. Ждёт raw visibility barrier.
2. Читает полный набор живых raw-спанов трейса на согласованном PIT.
3. Вычисляет searchable values и AND/OR совпадение правил по всему трейсу.
4. Объединяет результат с живым important registry.
5. Идемпотентно копирует полные spans/attributes/resources и обновляет registry.
6. CAS отмечает `important_processed_version` только после подтверждения всех записей.

Для уже важного трейса поздний фрагмент повторно копирует полный живой следа; естественные IDs устраняют дубли. `firstReceivedAt=min`, `lastReceivedAt=max`, `hasErrors=OR`; `expiresAt=max` только от реально новых `(traceId,ruleId)`.

### ADR-DP-07 — Обычный retention и raw index lifecycle имеют одного владельца

Phase 0 выбирает и фиксирует механизм, который воспроизводит текущие 10-минутные границы по `received_at` и запрещает запись expired/future records теми же правилами, что domain ingester.

Data Prepper управляет только записью в уже подготовленный concrete index. Provisioning/aliases/deletion выполняет TCS migrator/maintainer **либо** полностью Data Prepper/ISM, если spike докажет эквивалентные границы. Совместное нескоординированное управление template одного имени запрещено.

ISM по возрасту создания индекса сам по себе не доказывает retention по Kafka timestamp. Replay старой записи не должен воскрешать удалённый ordinary-трейс.

### ADR-DP-08 — Поиск строится сначала прямо по raw-атрибутам

Отдельный ordinary `tc-attribute` не создаётся заранее. Query adapter использует проиндексированные raw-атрибуты и для каждой уникальной `(key,value)` открывает точный cursor trace ID. AND реализуется k-way intersection в одном PIT, порядок и cursor — `trace_id DESC`.

Raw codec/mapping обязан обеспечить exact keyword semantics и каноническое представление значений. Если функциональный spike показывает, что конкретная raw-схема не может дать точный поиск без потери типов, это блокер выбранной схемы. Добавление отдельной attribute-проекции допускается только как новое ADR с оценкой двойной записи, а не автоматическим скрытым fallback.

### ADR-DP-09 — DLQ разделяются по ответственности

- Domain ingester сохраняет существующий `otlp-traces.dlq`: исходные key/value и заголовки причины/partition/offset.
- Raw Collector настраивается так, чтобы та же permanent decode error не блокировала партицию бесконечно; повторная публикация в Kafka DLQ из Collector не требуется, поскольку её уже выполняет domain group.
- Data Prepper DLQ используется для processor/sink failures и не подменяет Kafka DLQ. Она должна быть наблюдаемой и содержать достаточный идентификатор для расследования, без утечки секретов.
- Любой постоянный raw-reject оставляет соответствующую domain работу pending и отражается в метриках/алертах.

### ADR-DP-10 — Чтение остаётся точным и строгим

`OpenSearchReadSession` создаёт PIT на нужные raw/important/operation aliases, удаляет его в `finally`, задаёт `allow_partial_pit_creation=false` и `allow_partial_search_results=false` и отклоняет timeout, `terminated_early`, `_shards.failed` и неполный successful/skipped набор.

PostgreSQL transaction применяется только к settings. Она больше не используется как ложный общий snapshot для PostgreSQL + OpenSearch.

---

## 5. Пошаговый план реализации

Каждая задача выполняется вместе с тестами. Переход запрещён при красных тестах, NO-GO spike или несоответствии плана фактической реализации. Новые пункты помечать `[+]`, блокеры — `[!]`; план обновлять при изменении решений.

### Phase 0 — Доказательство стандартного raw-конвейера

#### Task 0.1 — Зафиксировать эталонный REST и domain contract

**Files:**
- Modify: `tcs-v2/tc-query-api/src/test/java/ru/aasmc/tracing/collector/query/StorageContractIT.java`
- Modify: `tcs-v2/tc-query-api/src/test/resources/storage-contract/golden-dataset.json`
- Modify: `tcs-v2/tc-query-api/src/test/resources/storage-contract/expected/rest.json`
- Create: `tcs-v2/tc-ingester/src/test/java/ru/aasmc/tracing/collector/ingest/HybridPipelineContractIT.java`

- [ ] Зафиксировать обязательные сценарии: разделённый трейс, replay, одинаковые микросекунды, unsigned IDs, критерии на разных спанах, typed attributes, late spans, expiry, operation merge и multi-value groups.
- [ ] Добавить ожидания двух consumer group и eventually consistent important/projector без изменения публичного JSON.
- [ ] Отделить проверки settings в PostgreSQL от trace-storage проверок, чтобы settings contract запускался независимо от raw backend.
- [ ] Добавить негативные сценарии raw unavailable, domain work unavailable, PostgreSQL unavailable, raw visibility timeout и частичного shard failure.
- [ ] Запустить зелёный baseline `mvn verify -pl tc-persistence,tc-ingester,tc-query-api -am` до изменения production-кода.

#### Task 0.2 — Выполнить реальный Collector → Data Prepper → OpenSearch spike

**Files:**
- Modify: `tcs-v2/tc-ingester/src/test/java/ru/aasmc/tracing/collector/ingest/CollectorCompatibilityE2EIT.java`
- Create: `tcs-v2/tc-ingester/src/test/java/ru/aasmc/tracing/collector/ingest/DataPrepperCompatibilityE2EIT.java`
- Create: `deploy/opensearch/otel-collector.yaml`
- Create: `deploy/opensearch/data-prepper-pipelines.yaml`
- Create: `deploy/opensearch/data-prepper-config.yaml`
- Modify: `tcs-v2/pom.xml`

- [ ] Выбрать и зафиксировать стабильные образы Collector/Data Prepper через `tc.image.otel-collector` и `tc.image.data-prepper`; проверить совместимость с OpenSearch 3.10.1.
- [ ] Настроить `kafkareceiver`/`otlp_proto`, OTLP exporter, unified `otlp` либо `otel_trace_source`, `otel_traces` и OpenSearch sink без `latest`, trust-all и зашитых секретов.
- [ ] Пропустить через реальные контейнеры записи стартера и проверить trace/span/resource/scope/events/links и все типы атрибутов в `_source`.
- [ ] Проверить `otel` и `opensearch` output formats на обратимость исходных ключей, точность int64/double, arrays/kvlist/bytes и отсутствие mapping explosion/conflicts.
- [ ] Проверить перенос повторяемых `tcs-searchable-attribute` и исходного Kafka timestamp до raw-документа; если стандартная конфигурация этого не даёт, записать точную развилку и NO-GO для обязательного контракта.
- [ ] Проверить document ID/create/routing/concrete bucket, replay после rollover, одинаковый и различный payload с тем же ключом.
- [ ] Проверить backpressure/retry/DLQ, kill Collector, kill Data Prepper, недоступность OpenSearch и частичный Bulk; установить фактический момент commit Kafka offsets.
- [ ] Запустить spike дважды на одних переиспользуемых контейнерах и сохранить успешные и неуспешные результаты без подмены реальных компонентов mocks.

#### Task 0.3 — Принять решение по raw-схеме и lifecycle

**Files:**
- Create: `agent/orchestration/reports/data-prepper-hybrid-spike.md`
- Modify: `agent/design-v2/12-data-prepper-hybrid-plan.md`

- [ ] Зафиксировать точные версии, выбранный output format, фактический raw JSON, mappings, document ID, index naming, `received_at`, commit/durability boundary и DLQ.
- [ ] Доказать либо опровергнуть возможность 10-минутного retention по `received_at` стандартной конфигурацией.
- [ ] Зафиксировать владельца templates/aliases/retention и отсутствие конфликтующих автоматических изменений Data Prepper.
- [ ] При невыполнении любого обязательного контракта отметить `[!] NO-GO` и продолжить план 11 вместо написания hybrid production-кода.
- [ ] При GO обновить имена полей/индексов и команды последующих задач по фактическому результату spike.

### Phase 1 — Версионированная инфраструктура hybrid raw path

#### Task 1.1 — Разделить provisioning raw и derived схем

**Files:**
- Modify: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/schema/OpenSearchSchemaProvisioner.java`
- Create: `tcs-v2/tc-opensearch/src/main/resources/opensearch/templates/raw-span-v1.json`
- Modify: `tcs-v2/tc-opensearch/src/main/resources/opensearch/templates/operation-work-v1.json`
- Remove после подтверждения неиспользуемости: `tcs-v2/tc-opensearch/src/main/resources/opensearch/templates/span-v1.json`
- Remove после подтверждения неиспользуемости: `tcs-v2/tc-opensearch/src/main/resources/opensearch/templates/attribute-v1.json`
- Remove после подтверждения неиспользуемости: `tcs-v2/tc-opensearch/src/main/resources/opensearch/templates/resource-v1.json`
- Remove: `tcs-v2/tc-opensearch/src/main/resources/opensearch/templates/settings-v1.json`
- Modify: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/schema/OpenSearchSchemaProvisionerIT.java`

- [ ] Использовать уже существующие client/provisioner/templates; не создавать параллельный второй OpenSearch module.
- [ ] Описать raw mapping по результатам Phase 0, включая `received_at`, `date_nanos`, exact IDs/attributes и безопасный mapping произвольных полей.
- [ ] Добавить в work template ожидаемые фрагменты, две processed versions/pending phases и fencing.
- [ ] Убрать из provisioner неиспользуемые ordinary PostgreSQL-подобные и settings resources только после подтверждения, что их не читает текущий код.
- [ ] Проверить идемпотентный повтор, конфликт template, отсутствие auto-create, атомарные aliases и неизменность старой версии схемы.
- [ ] Запустить `mvn verify -pl tc-opensearch-migrator,tc-opensearch -am`.

#### Task 1.2 — Добавить Collector/Data Prepper в Testcontainers

**Files:**
- Modify: `tcs-v2/tc-test-infra/src/main/java/ru/aasmc/tracing/testinfra/TcContainers.java`
- Modify: `tcs-v2/tc-test-infra/src/main/java/ru/aasmc/tracing/testinfra/TcContainersConfiguration.java`
- Create: `tcs-v2/tc-test-infra/src/main/java/ru/aasmc/tracing/testinfra/RawPipelineContainers.java`
- Create: `tcs-v2/tc-test-infra/src/main/java/ru/aasmc/tracing/testinfra/RawPipelineProbe.java`
- Modify: `tcs-v2/tc-test-infra/pom.xml`

- [ ] Запускать реальные Collector/Data Prepper в общей E2E network с Kafka и OpenSearch, фиксированными образами и health wait.
- [ ] Обеспечить изолированные consumer group/index prefix/reset для каждого теста и отсутствие зависимости от порядка классов.
- [ ] Реализовать probe raw search/refresh/count/get, pipeline metrics, consumer offsets и DLQ без чтения секретов в логах.
- [ ] Проверить повторный и параллельный запуск, корректную остановку контейнеров и отсутствие конфликтов фиксированных портов.
- [ ] Запустить `mvn verify -pl tc-test-infra,tc-ingester -am`.

#### Task 1.3 — Собрать raw path в Compose без переноса старых данных

**Files:**
- Modify: `docker-compose.yml`
- Modify: `start-demo.sh`
- Create: `deploy/opensearch/opensearch.yml`
- Modify: `deploy/opensearch/otel-collector.yaml`
- Modify: `deploy/opensearch/data-prepper-pipelines.yaml`
- Modify: `deploy/demo/verify/test_compose_contract.py`

- [ ] Добавить OpenSearch, migrator, Data Prepper и Collector с точными версиями, healthchecks, resource limits и зависимостями.
- [ ] Назначить raw consumer group `tc-raw-collector`, отличную от `tc-ingester`; не использовать одинаковый group ID.
- [ ] Настроить TLS/RBAC для production profile и минимальные index permissions; insecure-only конфигурацию оставить тестовой.
- [ ] Проверить запуск с пустых индексов и заново созданных settings, без чтения старых PostgreSQL trace tables/volumes.
- [ ] Добавить contract tests отсутствия `latest`, одинаковых group ID, открытого наружу OpenSearch/Data Prepper и неправильных dependencies.
- [ ] Запустить `docker compose config`, Python compose contracts и минимальный реальный raw smoke.

### Phase 2 — Чтение raw-спанов и поиск

#### Task 2.1 — Реализовать версионированный raw codec

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/raw/RawSpanDocument.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/raw/RawSpanCodec.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/raw/RawAttributeAccessor.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/raw/RawSpanCodecIT.java`

- [ ] Преобразовывать выбранный raw `_source` в существующие read/domain DTO без изменения публичных моделей.
- [ ] Сохранять unsigned ID order, наносекундную длительность, resource/scope и текущие правила root selection.
- [ ] Реализовать обратимое чтение атрибутов и канонические search values, совпадающие с `IndexedValues`.
- [ ] Проверить round-trip всех существующих encoding tests на реальных документах Data Prepper, включая пустые/отсутствующие resource и malformed document.
- [ ] Проверить явное отклонение неизвестной `schema_version` вместо угадывания полей.
- [ ] Запустить `mvn verify -pl tc-opensearch,tc-persistence -am`.

#### Task 2.2 — Реализовать строгий OpenSearch query execution

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/query/OpenSearchQueryExecutor.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/query/OpenSearchReadSession.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/query/OpenSearchQueryExceptionTranslator.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/query/OpenSearchQueryExecutorIT.java`
- Modify: `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/QueryTransactions.java`

- [ ] Реализовать PIT/search_after, server/client timeout, source filtering и обязательное удаление PIT.
- [ ] Проверять partial PIT/search, timed out, terminated early и все shard counters.
- [ ] Разделить PostgreSQL settings transactions и OpenSearch read session; не оборачивать оба хранилища в ложную общую транзакцию.
- [ ] Преобразовывать ошибки в существующие `ProblemDetail` и `QueryTimeoutException` без изменения OpenAPI.
- [ ] Покрыть успех, timeout, недоступность, partial failure и закрытие PIT на всех путях.
- [ ] Запустить `mvn verify -pl tc-opensearch,tc-query-api -am`.

#### Task 2.3 — Перенести trace/span readers и summaries на raw alias

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/raw/RawTraceReader.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/raw/RawTraceSummaryRepository.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/raw/RawTraceReaderIT.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/raw/RawTraceSummaryRepositoryIT.java`
- Modify: `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/PersistenceAdaptersConfiguration.java`

- [ ] Реализовать trace by ID с `receivedFrom`, routing, стабильным `(startTime,spanId)` порядком и лимитом 10 000.
- [ ] Реализовать span by ID с текущим tie-break и limit.
- [ ] Вычислять точные summary для страницы trace ID без `cardinality` и непроверенных bucket limits.
- [ ] Сохранить routing ordinary/important чтения и отсутствие двойного счёта в первый час.
- [ ] Прогнать общие reader/summary contracts на raw документах, созданных настоящим Data Prepper, а не только ручными fixtures.
- [ ] Запустить `mvn verify -pl tc-opensearch,tc-query-api -am`.

#### Task 2.4 — Реализовать AND-поиск и autocomplete прямо по raw-атрибутам

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/query/TraceIdCursorStream.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/query/IntersectingTraceIdStream.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/raw/RawAttributeSearchRepository.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/raw/RawAttributeKeyRepository.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/raw/RawAttributeSearchRepositoryIT.java`

- [ ] Реализовать отдельный точный cursor для каждой уникальной `(key,value)` и k-way intersection по `trace_id DESC` в одном PIT.
- [ ] Сохранить `[from,to)`, `receivedFrom`, дедупликацию критериев, limit+1 и существующий cursor.
- [ ] Ограничить concurrency query permits; не открывать восемь неограниченных запросов на каждый пользовательский поиск.
- [ ] Реализовать keys/values autocomplete без непроверенного `terms(size=N)` и с prefix только там, где это разрешено контрактом.
- [ ] Проверить критерии на разных спанах, repeated pairs, arrays, typed values, late spans и 100 страниц без дублей.
- [ ] Запустить общие `AttributeSearchRepositoryIT`, `AttributeKeyRepositoryIT`, `AttributeSearchIT` и storage contract.

#### Task 2.5 — Реализовать ordinary raw retention

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/raw/RawIndexRepository.java`
- Create: `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/partition/RawIndexMaintainer.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/raw/RawIndexRetentionIT.java`
- Modify: `deploy/opensearch/data-prepper-pipelines.yaml`

- [ ] Реализовать выбранный в ADR-DP-07 lifecycle с одним владельцем и текущими границами `RetentionWindow`.
- [ ] Не создавать старый bucket после удаления; replay expired записи не должен воскрешать ordinary trace.
- [ ] Координировать destructive maintenance lease/fencing и безопасно повторять частичный сбой.
- [ ] Проверить границы 60–70 минут, future timestamp, rollover replay, удаление во время чтения и сохранность important-индексов.
- [ ] Запустить shortened retention на реальном Compose и `mvn verify -pl tc-ingester,tc-opensearch -am`.

### Phase 3 — Domain ingest без ordinary SQL-записи

#### Task 3.1 — Заменить ordinary writer публикацией durable work

**Files:**
- Modify: `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/IngestService.java`
- Modify: `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/IngesterConfiguration.java`
- Modify: `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/kafka/OtlpRecordListener.java`
- Modify: `tcs-v2/tc-persistence/src/main/java/ru/aasmc/tracing/collector/persistence/OperationWorkRequestRepository.java`
- Create: `tcs-v2/tc-ingester/src/test/java/ru/aasmc/tracing/collector/ingest/DomainIngestServiceIT.java`

- [ ] Сохранить decoder, searchable headers, expiry/future checks и существующий Kafka DLQ.
- [ ] Убрать `SpanBatchWriter.write`, `ResourceWriteCache` и important copy из горячей SQL-транзакции; использовать построенный batch для описания ожидаемых raw-фрагментов.
- [ ] Публиковать work для каждого принятого trace ID, включая спаны без correlation keys, и увеличивать version при каждом новом фрагменте.
- [ ] Фиксировать domain offsets только после подтверждения всех work requests; повтор poll должен быть идемпотентным.
- [ ] Проверить максимальный размер poll/record, разбиение без потери span IDs, poison record, повтор и сбой после части work Bulk.
- [ ] Запустить `mvn verify -pl tc-ingester,tc-persistence -am`.

#### Task 3.2 — Реализовать OpenSearch work queue с двумя фазами

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/work/OpenSearchOperationWorkRequestRepository.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/work/RawSpanVisibility.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/work/WorkFragment.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/work/OpenSearchOperationWorkRequestRepositoryIT.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/work/RawSpanVisibilityIT.java`

- [ ] Реализовать идемпотентный request/version merge ожидаемых фрагментов и независимые pending important/operations.
- [ ] Реализовать bounded sorted streams для каждой фазы и CAS markProcessed по захваченной version.
- [ ] Реализовать visibility comparison полного набора `(traceId,spanId,receivedAt)` с пагинацией и без неограниченных terms.
- [ ] Не удалять completed work до обеих фаз и настроенного cleanup cutoff; requeueLiveTraces должен включать живые raw и unexpired important IDs.
- [ ] Проверить concurrent request во время обеих обработок, частичную raw видимость, replay, split-brain и повтор после timeout.
- [ ] Запустить `mvn verify -pl tc-opensearch,tc-ingester,tc-query-api -am`.

#### Task 3.3 — Развести наблюдаемость raw и domain consumer groups

**Files:**
- Modify: `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/IngestMetrics.java`
- Create: `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/DomainWorkMetrics.java`
- Modify: `deploy/opensearch/otel-collector.yaml`
- Modify: `deploy/opensearch/data-prepper-pipelines.yaml`
- Create: `deploy/opensearch/verify/check-pipeline-metrics.py`

- [ ] Публиковать отдельно raw consumer lag, domain consumer lag, Data Prepper recordsIn/Out/errors и OpenSearch Bulk failures.
- [ ] Добавить work pending по фазе, oldest pending age, raw visibility wait/timeout и число fragment retries.
- [ ] Не включать payload/searchable values в метрики и логи; использовать только IDs в ограниченном диагностическом контексте согласно политике проекта.
- [ ] Проверить alert scenarios: raw отстал, domain отстал, PostgreSQL недоступен, raw reject оставил work pending.
- [ ] Запустить Python contract tests и failure IT с реальными остановками компонентов.

### Phase 4 — Важные трейсы поверх raw + PostgreSQL rules

#### Task 4.1 — Реализовать important writer над raw-источником

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/important/OpenSearchImportantTraceWriter.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/important/OpenSearchImportantTraceMetadataRepository.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/important/OpenSearchImportantTraceWriterIT.java`
- Modify: `tcs-v2/tc-persistence/src/main/java/ru/aasmc/tracing/collector/persistence/ImportantTraceWriter.java`

- [ ] Отделить чтение полного raw-трейса от записи important copies; не предполагать, что ordinary SQL-транзакция существует.
- [ ] Сохранять deterministic IDs, registry, nested rule matches и important spans/attributes/resources идемпотентно.
- [ ] Вычислять stats из согласованного raw PIT после visibility barrier, сохраняя min/max/error latch и исходный firstReceivedAt.
- [ ] Реализовать findMatchingTraceIds для backfill тем же raw intersection и keyset cursor.
- [ ] Проверить новый/уже важный трейс, несколько правил, повтор work, поздний спан и сбой между registry/children.
- [ ] Запустить `mvn verify -pl tc-opensearch,tc-ingester -am`.

#### Task 4.2 — Добавить important work processor с PostgreSQL snapshot

**Files:**
- Modify: `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/important/ImportantTraceIngest.java`
- Modify: `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/important/ImportantRulesCache.java`
- Create: `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/important/ImportantWorkProcessor.java`
- Create: `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/important/ImportantWorkScheduler.java`
- Create: `tcs-v2/tc-ingester/src/test/java/ru/aasmc/tracing/collector/ingest/important/ImportantWorkProcessorIT.java`
- Modify: `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/IngesterConfiguration.java`

- [ ] Использовать существующие JDBC rule repository/revision и immutable snapshot; не создавать settings copy в OpenSearch.
- [ ] Для каждой захваченной work version сначала проверять raw visibility, затем AND критериев по всему трейсу и OR между правилами.
- [ ] Отмечать important processed только после полного copy; concurrent новая версия остаётся pending.
- [ ] При PostgreSQL/OpenSearch/raw failure оставлять работу pending с backoff, не блокируя независимый raw ingest.
- [ ] Проверить изменение правил между poll и processing, PostgreSQL outage, поздний спан, повтор и два экземпляра processor.
- [ ] Запустить `mvn verify -pl tc-ingester,tc-opensearch -am`.

#### Task 4.3 — Перенести backfill и безопасный cleanup

**Files:**
- Modify: `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/important/ImportantBackfill.java`
- Modify: `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/important/ImportantTraceMaintenance.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/important/OpenSearchImportantTraceMaintenanceRepository.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/important/OpenSearchImportantCleanupIT.java`

- [ ] Сохранить cursor по `(rule version,traceId)`, идемпотентный backfill живого raw-окна и ограничение concurrency.
- [ ] Реализовать registry `DELETING`, children-first/registry-last, CAS token и запрет `conflicts=proceed`.
- [ ] Не переносить backfill cursor только в память без доказанного безопасного restart; повтор версии правила не должен создавать дубли или бесконечно продлевать expiry.
- [ ] Проверить частичное удаление каждого family, новое совпадение во время cleanup, replay и повторный запуск.
- [ ] Выполнить сокращённый `deploy/demo/retention/run-important-retention.sh` на hybrid Compose.

#### Task 4.4 — Перенести important readers/search

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/important/OpenSearchImportantTraceReader.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/important/OpenSearchImportantTraceSearchRepository.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/important/ImportantTraceReadRepositoriesIT.java`
- Modify: `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/PersistenceAdaptersConfiguration.java`

- [ ] Использовать живой registry как обязательный фильтр expiry/rule/errors и скрывать `DELETING`.
- [ ] Объединять registry и important attribute cursors без дублей и приближённой статистики.
- [ ] Сохранить тот же trace URL до и после ordinary expiry и единый waterfall format.
- [ ] Проверить первый час без двойного счёта, ordinary expired → important visible, important expired → 404 и частично удалённые children.
- [ ] Запустить общие important reader/controller/query snapshot tests.

### Phase 5 — PostgreSQL settings без trace-зависимостей

#### Task 5.1 — Оставить settings CRUD полностью в PostgreSQL

**Files:**
- Modify: `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/PersistenceAdaptersConfiguration.java`
- Modify: `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/ImportantRuleSettingsService.java`
- Modify: `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/AnalyticsSettingsService.java`
- Modify: `tcs-v2/tc-query-api/src/test/java/ru/aasmc/tracing/collector/query/SettingsServicesIT.java`
- Modify: `tcs-v2/tc-query-api/src/test/java/ru/aasmc/tracing/collector/query/SettingsControllerIT.java`

- [ ] Явно регистрировать JDBC adapters только для rules/widgets/revision; raw/important/operation adapters регистрировать из `tc-opensearch`.
- [ ] Сохранить транзакционное increment revision, optimistic version и все 400/403/404/409 контракты.
- [ ] Убрать PostgreSQL fallback/replica assumptions из OpenSearch query path, не меняя settings DataSource.
- [ ] Проверить concurrent CRUD, revision snapshot во время ingest, PostgreSQL outage и отсутствие частичной OpenSearch settings mutation.
- [ ] Запустить `mvn verify -pl tc-query-api,tc-persistence -am`.

#### Task 5.2 — Сформировать settings-only схему для нового развёртывания

**Files:**
- Modify: `tcs-v2/tc-schema-changelog/src/main/resources/db/changelog/db.changelog-master.yaml`
- Create: `tcs-v2/tc-schema-changelog/src/main/resources/db/changelog/changes/005-hybrid-settings-baseline.sql`
- Modify: `tcs-v2/tc-schema-changelog/src/main/resources/db/changelog/changes/900-grants.sql`
- Modify: `deploy/postgres/init-tcs.sh`
- Modify: `tcs-v2/tc-test-infra/src/main/resources/testinfra/iac-bootstrap.sql`

- [ ] Для нового пустого развёртывания оставить только settings/control-plane таблицы и нужные grants; не выполнять DROP на существующих исторических БД.
- [ ] Сохранить роли migrator/ingester/query с минимально необходимыми privileges и UTC-настройки.
- [ ] Убрать partition functions и trace-table grants из нового baseline только после перевода всех adapters.
- [ ] Проверить миграцию с нуля, повторный запуск, права и отсутствие обращений к ordinary/projection tables.
- [ ] Запустить schema/persistence integration tests и dependency/SQL static checks.

### Phase 6 — Бизнес-операции и точная аналитика

#### Task 6.1 — Перевести OperationProjector на visibility barrier и CAS

**Files:**
- Modify: `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/OperationProjector.java`
- Modify: `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/OperationProjectionScheduler.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/operation/OpenSearchLeaseRepository.java`
- Create: `tcs-v2/tc-query-api/src/test/java/ru/aasmc/tracing/collector/query/HybridOperationProjectorIT.java`

- [ ] Убрать `REPEATABLE READ` и `PlatformTransactionManager` из OpenSearch projection path.
- [ ] Перед `OperationLinker` проверять raw visibility захваченной work version; неполный трейс не проецировать и не отмечать processed.
- [ ] Использовать lease/fencing для scheduler и CAS processed version при concurrent ingest.
- [ ] Сохранить обработку всех definitions, checkpoint fingerprint reset и requeue живых raw + important traces.
- [ ] Проверить raw before work, work before raw, поздний bridge, concurrent новую работу, lease expiry и stop-the-world pause.
- [ ] Запустить общие `OperationProjectorIT` с одним и двумя экземплярами.

#### Task 6.2 — Реализовать projection, merge и cleanup в OpenSearch

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/operation/OpenSearchOperationProjectionRepository.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/operation/OpenSearchImportantOperationRepository.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/raw/RawTraceAttributeLinks.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/operation/OpenSearchOperationProjectionRepositoryIT.java`

- [ ] Реализовать attribute links поверх raw и important с дедупликацией в первый час.
- [ ] Реализовать CAS merge наименьшим UUID, nested members/correlations, winner/tombstone и разрешение `mergedInto` при чтении.
- [ ] Сохранить primary values, OR errors, truncated pruning, important expiry candidate и registry verification.
- [ ] Реализовать generation/fingerprint reset и пагинированный cleanup без неограниченного terms.
- [ ] Проверить цепочки merge, сбой winner до tombstone, чтение во время merge, CAS conflict, expired/important members и `partial`.
- [ ] Запустить общие operation projection/business operation/important operation tests.

#### Task 6.3 — Реализовать точную аналитику по raw traces и операциям

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/analytics/OpenSearchAnalyticsRepository.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/analytics/ExactAnalyticsStreams.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/analytics/OpenSearchAnalyticsRepositoryIT.java`
- Modify: `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/PersistenceAdaptersConfiguration.java`

- [ ] Реализовать scalar/group traces по raw intersection и точной дедупликации `(traceId,groupValue)`.
- [ ] Реализовать operations по одному projection document на операцию и member attribute streams без graph walk в request path.
- [ ] Сохранить 21 bucket для overflow, `(count DESC,value)` order, errors и `dataAsOf`.
- [ ] Проверять все bucket remainder/shard counters и запретить `cardinality`/частичные ответы статическим ArchUnit правилом.
- [ ] Проверить пустые/непустые критерии, разные спаны, multi-value, important window, definition filter и timeout.
- [ ] Запустить общие analytics repository/controller/timeout tests и live analytics demo.

### Phase 7 — Сквозное развёртывание и приёмка

#### Task 7.1 — Перевести полный demo workflow на hybrid Compose

**Files:**
- Modify: `docker-compose.yml`
- Modify: `start-demo.sh`
- Modify: `deploy/demo/analytics/docker-compose.analytics.yml`
- Modify: `deploy/demo/retention/docker-compose.retention.yml`
- Modify: `deploy/demo/retention/docker-compose.important-retention.yml`
- Modify: `deploy/demo/verify/live_smoke.py`
- Modify: `deploy/demo/verify/verifier.py`

- [ ] Запускать PostgreSQL settings, raw OpenSearch path, domain ingester, оба projectors, query API и UI как единый новый стек.
- [ ] Создавать правила и виджеты заново через существующий `demo-settings-init`; не импортировать исторические данные.
- [ ] Дождаться не только health, но и raw visibility + обеих фаз work drain перед проверками.
- [ ] Проверить waterfall, span/attribute search, analytics, important, operations, OIDC admin/reader/noaccess и стандартные Dashboards, если они включены.
- [ ] Проверить отсутствие старых JDBC trace writes и отсутствие dual-write raw из Java.
- [ ] Запустить `docker compose config`, Python contracts и реальный `./start-demo.sh` с пустого состояния.

#### Task 7.2 — Провести failure и retention приёмку

**Files:**
- Create: `deploy/opensearch/verify/check-hybrid-acceptance.sh`
- Create: `deploy/opensearch/verify/hybrid_failure_drill.py`
- Create: `agent/orchestration/reports/data-prepper-hybrid-acceptance.md`

- [ ] Повторить одинаковый диапазон Kafka и проверить отсутствие логических дублей во всех API.
- [ ] Остановить Collector, Data Prepper, domain ingester, PostgreSQL и OpenSearch по отдельности; проверить документированное поведение и восстановление без ручного удаления state.
- [ ] Проверить частичный Bulk/raw reject: работа остаётся pending, ошибка наблюдается, частичная аналитика не возвращается как успех.
- [ ] Проверить shortened ordinary retention, important survival/expiry, поздние спаны и отсутствие воскрешения ordinary replay.
- [ ] Проверить bridge merge, projector drain после отставания raw и отсутствие зависших work requests после восстановления.
- [ ] Зафиксировать ACCEPT только по фактически запущенным проверкам; пропущенные проверки не считать успешными.

### Phase 8 — Удаление старого trace JDBC-пути и документация

#### Task 8.1 — Удалить неиспользуемые trace JDBC adapters

**Files:**
- Modify: `tcs-v2/pom.xml`
- Modify: `tcs-v2/tc-persistence/pom.xml`
- Modify: `tcs-v2/tc-ingester/pom.xml`
- Modify: `tcs-v2/tc-query-api/pom.xml`
- Modify: `tcs-v2/tc-persistence/src/main/java/ru/aasmc/tracing/collector/persistence/package-info.java`
- Modify: `tcs-v2/tc-schema-changelog/src/main/resources/db/changelog/db.changelog-master.yaml`

- [ ] После ACCEPT удалить JDBC ordinary/important/projection adapters, partition repository/functions и старые trace fixtures из runtime path.
- [ ] Сохранить JDBC settings repositories, PostgreSQL driver, Liquibase и `tc-schema-migrator`: PostgreSQL остаётся control-plane БД.
- [ ] Удалить `SpanBatchWriter`/ResourceWriteCache только если domain work больше не использует эти contracts; перенести общие row/DTO в подходящий модуль без циклических зависимостей.
- [ ] Проверить dependency tree и отсутствие SQL к trace tables, не удаляя datasource полностью.
- [ ] Повторить полный backend verify и clean hybrid demo после удаления кода.

#### Task 8.2 — Обновить документацию и базу знаний

**Files:**
- Modify: `README.md`
- Modify: `CLAUDE.md`
- Modify: `agent/design-v2/README.md`
- Modify: `agent/design-v2/01-technology-overview.md`
- Modify: `agent/design-v2/02-high-level-design.md`
- Modify: `agent/design-v2/03-low-level-design.md`
- Modify: `agent/design-v2/04-storage-design.md`
- Modify: `agent/design-v2/08-er-diagrams.md`
- Modify: `docs/knowledge-base/index.html`
- Create: `deploy/opensearch/runbook.md`

- [ ] Описать фактические два consumer path, raw Data Prepper schema, PostgreSQL settings, work visibility barrier, CAS/PIT и retention.
- [ ] Не оставлять утверждения, что PostgreSQL хранит трейсы или что important copy атомарна с raw Data Prepper write.
- [ ] Задокументировать версии, TLS/RBAC, DLQ, метрики двух lag, pending work, snapshot/restore обоих хранилищ и ограничения NRT.
- [ ] Обновить HTML-базу по фактическим потокам и проверить desktop/mobile, anchors и отсутствие JS errors.
- [ ] Проверить локальные Markdown-ссылки, `git diff --check` и соответствие документации реальному коду.
- [ ] Отметить только действительно выполненные пункты `[x]` и зафиксировать итоговый статус после независимой приёмки.

---

## 6. Обязательные проверки всего решения

### 6.1 Backend и контракты

```bash
mvn verify
python -m unittest discover -s deploy/demo/verify -p 'test_*.py'
python -m unittest discover -s deploy/demo/settings-init -p 'test_*.py'
```

Конкретные module-level команды указаны в задачах. Тесты Data Prepper обязаны запускать реальные образы; unit codec tests не заменяют E2E raw path.

### 6.2 UI

Использовать существующие команды `tc-ui` для unit, typecheck, build и browser E2E. При изменении поведения ожидания important/operations обновить MSW/unit/E2E в той же задаче; публичные маршруты и форматы не менять.

### 6.3 Функциональный сценарий

1. Сервис публикует три фрагмента одного login в разных Kafka-записях.
2. Raw path делает все фрагменты searchable; domain path создаёт work.
3. AND-поиск находит трейс по значениям с разных спанов.
4. Important rule копирует весь трейс и не продлевает expiry повтором.
5. Bridge-трейс объединяет две операции в наименьший UUID.
6. Ordinary retention удаляет raw-доступ, important waterfall остаётся, operation с неважными members показывает `partial`.
7. Important expiry физически удаляет copies/registry, API возвращает 404.
8. Replay всего диапазона не меняет счётчики, страницы и operation membership.

---

## 7. Основные риски и защита

| Риск | Последствие | Обязательная защита |
|---|---|---|
| Data Prepper меняет ключи/типы атрибутов | Неверный waterfall и поиск | Phase 0 round-trip всех типов + versioned codec |
| Kafka timestamp теряется в OTLP export | Неверные idempotency/retention/expiry | Обязательный `received_at` gate; NO-GO вместо `now()` |
| Raw group отстаёт от domain group | Неполный important/operation result | Durable expected fragments + visibility barrier |
| Domain group отстаёт от raw group | Raw виден, important/operations задержаны | Отдельный lag/pending monitoring; без потери work |
| Data Prepper commits раньше durable write | Скрытая потеря raw-спанов | Kill/restart/Bulk failure spike до реализации |
| Replay после rollover создаёт дубль | Дубли API и аналитики | Deterministic raw ID + create + contract replay |
| Poison record блокирует raw partition | Остановка raw ingest | Domain Kafka DLQ + проверенная permanent-error политика Collector |
| Настройки дублируются в двух БД | Конфликт ревизий | PostgreSQL — единственный settings owner |
| Projector использует SQL snapshot | Ложная атомарность | PIT/CAS/lease вместо `REPEATABLE READ` |
| Raw mapping explosion | Падение кластера/записи | Явный mapping, dynamic policy и реальные attribute fixtures |
| Ранняя ISM deletion | Потеря живых или important данных | Единый lifecycle owner и boundary tests |
| Два хранилища backup несогласованы | Восстановление rules без derived state | Независимые snapshots + golden API после restore; не обещать cross-store atomic snapshot |

---

## 8. Production-проверки после MVP

Эти пункты не входят в текущий функциональный MVP, но обязательны перед production:

- Профиль M: 20 000 спанов/с в среднем и 60 000 спанов/с на пике два часа на конечной конфигурации.
- p95 Kafka → raw searchable ≤ 10 с и отдельные p95 raw → important/operations.
- Нагрузка одновременно с exact search, backfill и operation merge; отсутствие неограниченного lag обеих groups.
- Capacity raw-индексов со всеми атрибутами, important copies и двух consumer pipelines; сравнение фактического диска с планом 11.
- Потеря узла OpenSearch, rolling restart Collector/Data Prepper, persistent queue/DLQ sizing и восстановление.
- Согласованная процедура backup/restore PostgreSQL settings и OpenSearch derived state с golden API после восстановления.

---

## 9. Источники

### Компоненты стандартного конвейера

- [OpenTelemetry Kafka receiver — OTLP encodings, headers, message marking](https://github.com/open-telemetry/opentelemetry-collector-contrib/tree/main/receiver/kafkareceiver).
- [Data Prepper Trace Analytics — стандартный raw/service-map pipeline](https://docs.opensearch.org/latest/data-prepper/common-use-cases/trace-analytics/).
- [Data Prepper OTLP source — OTLP/gRPC/HTTP и output formats](https://docs.opensearch.org/latest/data-prepper/pipelines/configuration/sources/otlp-source/).
- [Data Prepper `otel_traces` — trace-group enrichment и cache semantics](https://docs.opensearch.org/latest/data-prepper/pipelines/configuration/processors/otel-traces/).
- [Data Prepper OpenSearch sink — document ID, create/index, routing, Bulk, retries и DLQ](https://docs.opensearch.org/latest/data-prepper/pipelines/configuration/sinks/opensearch/).
- [Data Prepper pipelines — end-to-end acknowledgments](https://docs.opensearch.org/latest/data-prepper/pipelines/pipelines/).
- [OpenSearch Dashboards Trace Analytics](https://docs.opensearch.org/latest/observing-your-data/trace/ta-dashboards/).

### Исходный код TCS

- `tcs-v2/tc-ingester/src/test/java/ru/aasmc/tracing/collector/ingest/CollectorCompatibilityE2EIT.java` — существующий реальный Collector contract.
- `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/IngestService.java` — текущий decode/DLQ/ordinary/important порядок.
- `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/write/IngestBatchBuilder.java` — searchable values и fragment model.
- `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/important/ImportantBackfill.java` — versioned backfill cursor.
- `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/OperationProjector.java` — текущая pending work и projection семантика.
- `tcs-v2/tc-query-api/src/test/java/ru/aasmc/tracing/collector/query/StorageContractIT.java` — golden REST baseline.
- `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/schema/OpenSearchSchemaProvisioner.java` — существующий versioned provisioning.
- `tcs-v2/tc-test-infra/src/main/java/ru/aasmc/tracing/testinfra/TcContainers.java` — PostgreSQL/Kafka/OpenSearch и общая E2E network.
