# 04 — TCS v2: проект хранения OpenSearch

**Связанные документы:** [02 Высокоуровневый проект](02-high-level-design.md) · [03 Компоненты](03-low-level-design.md) · [08 Модель документов](08-er-diagrams.md) · [Runbook](../../deploy/opensearch/runbook.md)

Авторитетные источники: JSON templates в `tcs-v2/tc-opensearch/src/main/resources/opensearch/templates/`, адаптеры `tc-opensearch`, `tc-ingester`, `tc-query-api` и Compose. Документ описывает реализацию `00f2a07`, а не исторический PostgreSQL-план.

## 1. Границы и принципы

- Единственное хранилище — OpenSearch `3.10.1`; официальный Java client `3.11.0`.
- MVP: один узел, один primary shard и ноль replicas на индекс. HA, sharding, production sizing, TLS/RBAC production profile и snapshot restore отложены.
- Реализация начинается с пустого хранилища. Нет PostgreSQL migration, dual write, shadow consumer или reverse export. Старые PostgreSQL volumes/backups не читаются и не удаляются.
- Обычные записи идемпотентны по deterministic natural IDs. Нет многоуровневой ACID-транзакции: частичный Bulk восстанавливается повтором.
- Чтения строгие: PIT на один бизнес-запрос, точный total, запрет partial shards и timeout.
- Координация использует CAS, `seq_no`/`primary_term`, lease и fencing tokens вместо JDBC locks/transactions.

## 2. Namespace и templates

По умолчанию prefix `tc`, schema version `v1`. Provisioner загружает 12 templates:

| Семейство | Назначение |
|---|---|
| `span-v1` | Ordinary спаны и полный OTLP payload |
| `attribute-v1` | Канонические searchable-значения |
| `resource-v1` | Ordinary resource attributes/schema URL |
| `important-span-v1`, `important-attribute-v1`, `important-resource-v1` | Долговременные копии важного трейса |
| `important-registry-v1` | Срок жизни, matched rules, LIVE/DELETING и cleanup token |
| `settings-v1` | Виджеты, правила, criteria и per-document domain version |
| `operation-v1` | Проекция операции, members/correlations, merge tombstones |
| `operation-work-v1` | Pending request/processed versions |
| `operation-checkpoint-v1` | Checkpoint и generation определения |
| `lease-v1` | Координация owners и монотонные fencing tokens |

Общие settings: `number_of_shards=1`, `number_of_replicas=0`, `refresh_interval=1s` (100 мс в Compose), `translog.durability=request`, `codec=best_compression`.

Mappings используют strict root, `_source`, keyword IDs, `date_nanos` timestamps и точные numeric types. Произвольные OTLP `attributes`, `events`, `links`, `dropped_counts`, `scope_attributes` имеют `dynamic:false`, поэтому ключи производителя не изменяют mapping. `content_hash` и `schema_version` присутствуют в документах.

## 3. Ordinary receivedAt buckets

Имена:

```text
tc-span-v1-yyyyMMddtHHmmssz
tc-attribute-v1-yyyyMMddtHHmmssz
tc-resource-v1-yyyyMMddtHHmmssz
```

Суффикс — нижняя граница UTC bucket. По умолчанию bucket 10 минут. `receivedAt` — timestamp записи Kafka, поэтому replay попадает в тот же bucket. Время начала спана используется для query filters, но не для физического retention.

Read aliases:

```text
tc-span-read-v1
tc-attribute-read-v1
tc-resource-read-v1
```

`OpenSearchSchemaProvisioner` создаёт current/next buckets при запуске migrator. `OpenSearchIndexMaintainer` впоследствии обеспечивает диапазон `expiryBoundary..coverUntil` и атомарно reconciles aliases. Auto-create отключён. Неканоническое имя в versioned namespace отклоняется, а не переименовывается/удаляется автоматически.

Bucket — единица retention, а не дополнительный shard: каждый concrete index независимо имеет ровно один primary shard.

## 4. Документы и deterministic IDs

### 4.1 Ordinary

- Span: `_id = traceId:spanId:receivedAtEpochMillis`.
- Attribute: `_id = SHA-256(traceId|spanId|key|value|receivedAtEpochMillis)`.
- Resource: `_id = unsignedHex(resourceHash)` внутри того же bucket.

Trace ID — 32 lowercase hex, span/resource ID — 16 lowercase hex. Так сохраняются signed bits и unsigned lexicographic order.

Span содержит received/start/end/duration, parent/resource IDs, flags/kind/status, service/name/scope, status/trace state и полный OTLP JSON. Attribute содержит trace/span IDs, key/value и timestamps. Resource содержит hash, attributes и schema URL.

### 4.2 Important

- Important span: `traceId:spanId` без receivedAt.
- Important attribute: SHA-256 от `traceId|spanId|key|value` без receivedAt.
- Important resource: `traceId:unsignedResourceHash`.
- Registry: trace ID; nested `rule_matches` хранит снимки правил и их expiry.

Эти natural keys позволяют повторно копировать трейс без дублей и сохранять первый `receivedAt`/исходный `expiresAt`.

### 4.3 Settings и operations

Settings document содержит `kind`, `id`, `name`, widget fields или rule retention, собственную domain `version`, timestamps и nested `criteria.position/key/value`. Глобальной revision нет: `ImportantRulesCache` загружает полный bounded PIT snapshot правил на каждый ingest batch.

Operation document содержит `id`, `definition_name`, `definition_fingerprint`, `generation`, `primary_values`, `started_at`, `ended_at`, `has_errors`, `truncated`, `partial`, `important_expires_at`, `merged_into`, `fencing_token` и nested `members`/`correlations`.

Work/checkpoint/lease имеют отдельные permanent indices и собственные version/CAS/fencing поля.

## 5. Путь записи и replay

`OpenSearchBulkExecutor` разбивает NDJSON по действиям и байтам. Для каждого sub-bulk:

1. выполняется `POST /_bulk` с `wait_for_active_shards=1`;
2. проверяются HTTP status, `errors`, число items и каждый `create.status`;
3. проверяется полный `_shards` результат;
4. transport/429/503/timeout повторяются ограниченно с backoff+jitter;
5. mapping и другие non-retriable failures отклоняются без скрытия;
6. 409 проверяется realtime GET с исходным routing.

Дубль считается успешным только при совпадении `content_hash`. Совпадение natural ID с другим содержимым — конфликт. Ordinary resource допускает отличие только `seen_at`, поскольку его ID является хешем содержимого ресурса.

Подтверждённые части Bulk не откатываются. Kafka retry повторяет весь логический пакет: уже созданные документы доказываются как дубли, остальные создаются. Offsets фиксируются только после полного успеха.

`refresh=true` не применяется на горячем пути. Search visibility наступает по обычному refresh interval; realtime GET и search имеют разную видимость до refresh.

## 6. Путь чтения

`OpenSearchQueryExecutor` ограничивает concurrency permits. Для одного бизнес-запроса:

1. выбираются нужные read aliases;
2. создаётся PIT с `allow_partial_pit_creation=false`;
3. все search/composite/search_after выполняются в одном PIT;
4. задаются server timeout, `allow_partial_search_results=false` и `track_total_hits=true`;
5. отклоняются timeout, failed/incomplete shards и неподтверждённый partial response;
6. PIT удаляется в `close()`, permit возвращается.

PIT ID не добавляется в публичный cursor. Межстраничный keyset остаётся живым и не утверждает неизменный snapshot между HTTP-запросами.

Поиск по атрибутам пересекает trace ID по всему трейсу, а не по одному спану. Повторяющиеся критерии дедуплицируются. Composite `after_key` и keyset по trace ID сохраняют детерминированный порядок без приближённых агрегаций. Аналитика использует точные filters/aggs и limit+1 для overflow; `cardinality` запрещена.

## 7. Операции и tombstones

Projector связывает трейсы ограниченным обходом и записывает операцию. При позднем merge:

- winner — минимальный UUID;
- winner CAS обновляет members/correlations и агрегаты;
- losers получают `mergedInto=winner` после успешного winner;
- читатели разрешают цепочки и дедуплицируют winner;
- конфликт вызывает ограниченный перечитывающий retry;
- generation/checkpoint и fencing запрещают старому owner перезаписать новое состояние.

`partial=true` означает, что часть members больше недоступна после ordinary expiry. `dataAsOf` берётся из checkpoint. Tombstones удаляются по настроенному grace; временное сосуществование winner/loser не меняет публичный результат.

## 8. Настройки

`tc-settings-v1` хранит отдельные документы виджетов и правил. Criteria — nested и сохраняют порядок. Update/delete используют собственную optimistic `version` и CAS по ней и `_seq_no/_primary_term`. Отдельной глобальной revision нет: `ImportantRulesCache` загружает полный bounded PIT snapshot правил на каждый ingest batch.

Retention правила не пересчитывает старый `expiresAt`. Backfill перепроверяет только живые OpenSearch ordinary spans и не является переносом данных из другого backend.

## 9. Retention и cleanup

### 9.1 Ordinary

По умолчанию `window=1h`, `partition-width=10m`, `partitions-ahead=30m`, `drop-grace=1m`, `maintenance-interval=1m`.

Maintenance:

1. обеспечивает current/future coverage;
2. исключает expired buckets из read aliases;
3. получает lease и проверяет его перед каждым delete;
4. удаляет expired concrete indices;
5. увеличивает `tcs.partitions.dropped` только после фактического delete.

Повтор после частичного сбоя не возвращает expired bucket в alias. Late write не воскрешает удалённый bucket. Ресурсные buckets имеют тот же lifecycle, что span/attribute buckets, поэтому отдельного SQL resource cleanup нет.

### 9.2 Important

Registry с `expires_at <= now` или уже `DELETING` выбирается ограниченной страницей. LIVE получает `DELETING` и новый per-trace token. Cleanup синхронно удаляет attributes, spans, resources с `conflicts=abort`, проверяет token перед каждым шагом и удаляет registry последним через CAS.

DELETING невидим читателям. Failure/conflict оставляет состояние для повтора с тем же token. Orphaned important resources удаляются отдельно после проверки отсутствия ссылающихся спанов.

## 10. Provisioning и конфигурация

`tc-opensearch-migrator` запускается до ingester/query-api и завершается нулевым кодом только после полного provisioning. Повтор идемпотентен, но несовместимый ресурс вызывает ошибку, а не скрытую мутацию.

Основные переменные Compose:

- `TCS_OPENSEARCH_URIS=http://opensearch:9200`;
- `TCS_OPENSEARCH_INSECURE=true` только для изолированного demo;
- `TCS_OPENSEARCH_SCHEMA_REFRESH_INTERVAL=100ms`;
- `TCS_RETENTION_WINDOW=1h`;
- `TCS_RETENTION_PARTITION_WIDTH=10m`;
- `TCS_RETENTION_PARTITIONS_AHEAD=30m`.

Клиент поддерживает HTTPS trust store, credentials, hostname verification и pool timeouts, но production TLS/RBAC profile не подготовлен и не проверен.

## 11. Проверенные и отложенные свойства

Task 8.1 подтверждает функциональные read/write/search/analytics/important/operation/settings paths и отсутствие JDBC/PostgreSQL dependencies. Результаты: TCS **513**, demo **12**, Python **25**, UI **74**.

Не проверялись HA, shard/node loss, profile-M, production sizing, production TLS/RBAC и snapshot restore. Они не должны выводиться из наличия OpenSearch API или клиентских настроек.
