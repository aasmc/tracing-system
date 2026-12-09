# 02 — Trace Collector System v2: высокоуровневый проект

**Связанные документы:** [01 Технологии](01-technology-overview.md) · [03 Компоненты](03-low-level-design.md) · [04 Хранение](04-storage-design.md) · [08 Модель документов](08-er-diagrams.md) · [Runbook](../../deploy/opensearch/runbook.md)

Документ описывает фактическую реализацию после Task 8.1 (`00f2a07`). Более ранние планы сохранены как история проектирования; при расхождении приоритет имеют код и Compose.

## 1. Назначение и границы

TCS v2 принимает OTLP-трейсы Spring Boot-сервисов из Kafka, сохраняет их в OpenSearch и предоставляет поиск, детали трейсов, аналитику, бизнес-операции, важные трейсы и React UI.

Функциональные требования:

1. Принимать `ExportTraceServiceRequest` из `otlp-traces`, включая фрагменты одного трейса.
2. Делать replay идемпотентным и отправлять недекодируемые записи в `otlp-traces.dlq`.
3. Хранить ordinary данные ограниченное окно (по умолчанию час), important — до отдельного `expiresAt`.
4. Читать trace/span по ID и искать по searchable-атрибутам с AND и keyset-пагинацией.
5. Объединять трейсы по бизнес-ключам в проекцию операций и предоставлять аналитику.
6. Позволять администратору менять виджеты и правила важности без пересборки.
7. Защищать API OIDC JWT, различая `tcs.read` и `tcs.admin`.

**Граница MVP:** один узел OpenSearch, один primary shard и ноль replicas на индекс. HA, sharding, production sizing, profile-M, production TLS/RBAC и snapshot restore отложены. Функциональная нагрузка демо не является performance claim.

**Начальное состояние:** пустое OpenSearch-хранилище. Переноса PostgreSQL-данных, dual write, shadow consumer и reverse export нет. Старые PostgreSQL volumes/backups не читаются и не удаляются. JDBC, Liquibase и связанные modules удалены.

## 2. C4 — контекст

```mermaid
flowchart LR
    svc[Spring Boot services<br/>starter v2] -->|OTLP/protobuf, key=traceId| kafka[(Kafka<br/>otlp-traces)]
    kafka --> ingester[tc-ingester]
    ingester -->|poison| dlq[(otlp-traces.dlq)]
    ingester --> os[(OpenSearch)]
    migrator[tc-opensearch-migrator] --> os
    os --> query[tc-query-api]
    query --> ui[tc-ui]
    analyst([Support engineer]) --> ui
    ui -->|OIDC| oidc[OIDC provider]
    kafka -. optional .-> collector[OTel Collector]
```

Каждая запись содержит спаны одного трейса и стандартный OTLP/protobuf. Дополнительный Collector может читать топик без преобразования; TCS от него не зависит.

## 3. Контейнеры

```mermaid
flowchart TB
    kafka[(otlp-traces)] --> ingester[tc-ingester<br/>Kafka batch listener<br/>+ ordinary/important maintenance]
    migrator[tc-opensearch-migrator<br/>one-shot provisioning job] --> os[(OpenSearch<br/>1 node)]
    ingester -->|Bulk/create| os
    os --> query[tc-query-api<br/>Spring MVC + OpenSearch adapters]
    query --> ui[tc-ui<br/>React SPA]
```

| Контейнер | Обязанности |
|---|---|
| `tc-ingester` | Декодирует OTLP, извлекает searchable-значения, пишет ordinary/important документы и operation work, подтверждает Kafka offsets после полного успеха, обслуживает retention и backfill важных правил. |
| `tc-query-api` | Собирает трейсы, выполняет PIT-запросы, поиск и аналитику, читает операции и настройки, предоставляет REST/OpenAPI. |
| `tc-opensearch` | Содержит клиентскую конфигурацию, templates/provisioning primitives, Bulk/read sessions и адаптеры хранения. |
| `tc-opensearch-migrator` | Однократно создаёт и проверяет templates, permanent indices, current/next buckets и aliases. |
| `tc-ui` | Поиск, waterfall, операции, analytics, important и settings; не обходит авторизацию API. |
| `tc-persistence` | Содержит только доменные порты, rows/DTO, routing adapters и testmodel builders, но не JDBC-реализации. |
| `tc-test-infra` | Kafka/OpenSearch Testcontainers, WireMock, clocks и test fixtures. |

Модулей `tc-schema-changelog` и `tc-schema-migrator` больше нет. `spring-tx` остаётся только как API data-access exceptions, а не как transaction manager.

## 4. Поток записи

1. `BatchSpanProcessor` передаёт спаны starter; экспортёр группирует их по trace ID и отправляет одну запись на трейс.
2. Значение — OTLP/protobuf `ExportTraceServiceRequest`; key — 32 lowercase hex; searchable-ключи перечислены повторяющимися headers.
3. Ingester валидирует protobuf и доменные идентификаторы. Poison record сохраняется в DLQ с исходными key/value и причиной; обработка продолжается.
4. `receivedAt` выбирает concrete UTC bucket для span/attribute/resource. Maintenance создаёт buckets заранее; auto-create отключён.
5. Bulk executor разбивает действия по actions/bytes и использует deterministic `_id` с `create`. Каждый item и shard result проверяется.
6. Повтор 409 принимается только после realtime GET и совпадения `content_hash`. Другой документ с тем же natural ID — конфликт.
7. Частично принятый Bulk не откатывается: Kafka retry повторяет deterministic create-операции. Offsets фиксируются только после полного успеха ordinary/important/work записи.
8. Search visibility наступает после обычного refresh interval; `refresh=true` на горячем пути не используется.

OpenSearch не предоставляет многоуровневую ACID-транзакцию, поэтому вместо rollback применяются детерминированные ID, проверка каждого ответа и безопасный replay.

## 5. Поток чтения

- Ordinary trace/span читается из живых read aliases; после ordinary expiry important registry маршрутизирует чтение в permanent important indices.
- Один бизнес-запрос открывает PIT с `allow_partial_pit_creation=false`. Все связанные поиски используют один PIT и затем удаляют его.
- `allow_partial_search_results=false`, серверный timeout и точный `track_total_hits` обязательны. Timeout, failed/incomplete shards и неподтверждённый partial response отклоняются.
- Публичный cursor содержит keyset position, но не PIT ID. Межстраничный снимок поэтому не обещается неизменным.
- Поиск по критериям пересекает потоки trace ID по всему трейсу, а не по одному спану. Повторяющиеся пары критериев дедуплицируются; порядок — `trace_id DESC`.
- Analytics использует точные счётчики и группы; приближённая `cardinality` запрещена.

## 6. Операции и настройки

`OperationProjector` обрабатывает pending work и сохраняет документ операции. Поздняя связь может слить два экземпляра:

- winner — минимальный UUID;
- members/correlations дедуплицируются;
- loser получает `mergedInto` tombstone после успешного winner CAS;
- читатель разрешает цепочку tombstones;
- generation/checkpoint и lease/fencing предотвращают запись устаревшего владельца.

Виджеты и правила — отдельные документы `tc-settings-v1` с nested criteria и собственной optimistic `version`. CAS использует её вместе с `_seq_no/_primary_term`. Отдельной глобальной revision нет: на каждый ingest batch `ImportantRulesCache` загружает полный bounded PIT snapshot правил. Новое/изменённое правило запускает backfill только по живым OpenSearch ordinary spans; это не PostgreSQL backfill.

## 7. Retention и важные трейсы

Ordinary `span`, `attribute`, `resource` разбиваются по `receivedAt` на 10-минутные concrete buckets. Maintenance обеспечивает покрытие, исключает expired buckets из aliases и удаляет их под lease/fencing. Удаление целого bucket не является sharding и не требует `DELETE` отдельных документов.

Important registry хранит исходные timestamps, `expiresAt` и snapshots правил. Replay не продлевает срок. Cleanup переводит registry в невидимый `DELETING`, удаляет children с per-trace fencing token и затем registry. Частичный сбой повторяется без открытия удаляемого трейса читателям.

После ordinary expiry important members остаются доступными; операция может стать `partial=true`. После important expiry трейс исчезает из чтения, а затем физически удаляется.

## 8. Принятые архитектурные решения

| ID | Решение |
|---|---|
| ADR-01 | Передавать стандартный OTLP/protobuf поверх Kafka, одну запись на трейс. |
| ADR-02 | Фиксировать offsets только после полного подтверждения записи; poison — в DLQ. |
| ADR-03 | Удалять ordinary retention целыми concrete receivedAt buckets. |
| ADR-04 | Собирать трейс и сводку при чтении, не поддерживать отдельный summary document. |
| ADR-05 | Индексировать только объявленные searchable-значения в отдельных attribute documents. |
| ADR-06 | Связывать бизнес-операции ограниченным обходом корреляций и сохранять проекцию. |
| ADR-07 | Использовать только OpenSearch: deterministic create/Bulk, PIT для чтения, CAS/fencing для координации. |
| ADR-08 | Начинать с пустого хранилища без PostgreSQL migration, dual write и reverse export. |
| ADR-09 | Принять одноузловой MVP 1 shard/0 replicas; HA/performance/production restore не заявлять. |

## 9. Безопасность и эксплуатация

UI использует Authorization Code + PKCE. Query API — OAuth2 resource server: GET требует `tcs.read`, mutation настроек — `tcs.admin`. Демонстрационные пользователи и пароли предназначены только для loopback.

OpenSearch security plugin отключён только в изолированном Compose без публикации порта. Клиентские TLS-настройки существуют, но production TLS/RBAC profile не создан и не проверен.

Prometheus metrics ingester доступны внутри Compose. У query API endpoint `/actuator/prometheus` в текущей конфигурации закрыт через `prometheus-allowed-cidrs=[]`; для него используются `/actuator/health` и защищённые бизнес-запросы, а открытие metrics требует явной allowlist. Полезные сигналы: ingest outcomes, Bulk retries/failures, ordinary coverage, dropped buckets, important backfill/cleanup и Kafka consumer lag. Команды — в [runbook](../../deploy/opensearch/runbook.md).

## 10. Проверка и непроверенные предположения

Task 8.1 принят: **TCS 513**, **demo 12**, **Python 25**, **UI 74**. Пройдены полный TCS verify с OpenSearch/Kafka Testcontainers, demo E2E, Python contracts, UI typecheck/build и fresh functional start.

Не проверялись: HA, node loss, production sharding/sizing, profile-M, production TLS/RBAC и snapshot restore. Исторические PostgreSQL benchmarks и counts относятся к прежней реализации и не являются текущими характеристиками.
