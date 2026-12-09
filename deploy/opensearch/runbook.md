# OpenSearch runbook — локальный одноузловый MVP

Документ описывает только фактический Compose-стек TCS v2: один узел OpenSearch `3.10.1`, один primary shard и ноль replicas на индекс. Он не является production runbook. HA, sharding, production sizing/profile-M, TLS/RBAC production profile и snapshot restore отложены и здесь не заявляются как проверенные.

TCS начинает с **пустого OpenSearch**. PostgreSQL data migration, dual write, shadow consumer, backfill PostgreSQL-данных и reverse export отсутствуют. Старые PostgreSQL volumes/backups не читаются и не удаляются. `ImportantBackfill` относится только к повторной проверке живых OpenSearch-спанов при изменении правил важности, а не к переносу данных.

## 1. Запуск

Из корня репозитория:

```bash
./start-demo.sh
```

Скрипт загружает `.env` и необязательный `.env.local`, собирает образы и запускает:

- долгоживущие `opensearch`, `kafka`, `keycloak`, `ingester`, `query-api`, `account-service`, `audit-service`, `idp-service`, `tc-ui`, `load-generator`;
- одноразовые `kafka-init`, `migrator`, `keycloak-init`, затем `demo-settings-init`.

Ручной эквивалент запуска:

```bash
docker compose up --build -d
docker compose ps -a
docker compose logs --no-color kafka-init migrator keycloak-init
```

Успешный `migrator` имеет код выхода 0. Его ошибку нельзя игнорировать: ingester/query-api зависят от успешного provisioning.

Остановка:

```bash
docker compose down       # сохраняет opensearch-data
docker compose down -v    # удаляет данные только выбранного Compose project
```

Повторный `./start-demo.sh` и `demo-settings-init` не создаёт дубликаты начальных настроек: виджеты и правила ищутся по имени.

## 2. Health и provisioning

```bash
docker compose ps -a
curl -fsS http://localhost:8081/actuator/health
curl -fsS http://localhost:8082/actuator/health
curl -fsS http://localhost:9080/realms/tcs/.well-known/openid-configuration

docker compose exec -T ingester wget -qO- http://127.0.0.1:8080/actuator/health
docker compose exec -T opensearch curl -fsS \
  'http://127.0.0.1:9200/_cluster/health?pretty'
```

Порт 9200 **не опубликован на хост**. Все OpenSearch API ниже вызываются через `docker compose exec`, без открытия дополнительного порта.

`tc-opensearch-migrator` выполняет идемпотентный `OpenSearchSchemaProvisioner.provision()`:

1. запрещает `action.auto_create_index`;
2. создаёт или проверяет versioned templates;
3. создаёт permanent indices;
4. создаёт current/next ordinary buckets;
5. атомарно reconciles read aliases.

Существующий ресурс не перезаписывается молча. Несовместимые template, mapping, `number_of_shards`, `number_of_replicas`, `refresh_interval`, `codec` или `translog.durability` останавливают provisioning. Проверка фактических settings:

```bash
docker compose exec -T opensearch curl -fsS \
  'http://127.0.0.1:9200/tc-span-v1-*/_settings?pretty&filter_path=*.settings.index.number_of_shards,*.settings.index.number_of_replicas,*.settings.index.refresh_interval,*.settings.index.translog.durability'
docker compose exec -T opensearch curl -fsS \
  'http://127.0.0.1:9200/_index_template/tc-span-v1?pretty'
```

Ожидаемые значения для каждого индекса: `number_of_shards=1`, `number_of_replicas=0`, `translog.durability=request`, `codec=best_compression`. В Compose refresh interval — `100ms`, по умолчанию в приложении — `1s`.

## 3. Пользователи и UI

| Пользователь | Пароль по умолчанию | Scope |
|---|---|---|
| `demo` | `demo` | `tcs.read` |
| `admin` | `admin` | `tcs.read`, `tcs.admin` |
| `noaccess` | `noaccess` | нет TCS scope |

Локальные значения переопределяются `DEMO_USER_PASSWORD`, `ADMIN_USER_PASSWORD`, `NOACCESS_USER_PASSWORD` в `.env.local`. `KEYCLOAK_ADMIN_PASSWORD` относится к администратору Keycloak, а не к пользователю TCS `admin`.

Адреса:

- UI: `http://localhost:8080`;
- analytics: `/`, important: `/important`, settings: `/settings`;
- Query API: `http://localhost:8081`;
- IdP: `http://localhost:8082`;
- Keycloak realm: `http://localhost:9080/realms/tcs`.

Полезные идентификаторы:

```bash
# session_id успешной операции: выбирайте scenario=success и outcome=completed одновременно
docker compose logs --no-color load-generator

# Бизнес-операции и трейсы затем ищутся по idp.auth_session_id=<sessionId>.
# URL трейса: /traces/<traceId>?span=<spanId>
# Операция: /operations/idp.login?key=idp.auth_session_id&value=<sessionId>
```

Детерминированный ручной бизнес-поток `u-42` описан в [demo README](../../opentelemetry-demo/README.md). API — в [OpenAPI](../../tcs-v2/tc-query-api/src/main/resources/openapi/tc-query-api.openapi.yaml).

## 4. Индексы и aliases

Ordinary families:

- `tc-span-v1-yyyyMMddtHHmmssz`;
- `tc-attribute-v1-yyyyMMddtHHmmssz`;
- `tc-resource-v1-yyyyMMddtHHmmssz`.

Суффикс — нижняя граница UTC bucket. По умолчанию bucket длится 10 минут. Read aliases: `tc-span-read-v1`, `tc-attribute-read-v1`, `tc-resource-read-v1`.

Permanent indices:

- `tc-important-span-v1`, `tc-important-attribute-v1`, `tc-important-resource-v1`, `tc-important-registry-v1`;
- `tc-settings-v1`;
- `tc-operation-v1`, `tc-operation-work-v1`, `tc-operation-checkpoint-v1`, `tc-lease-v1`.

Проверки:

```bash
docker compose exec -T opensearch curl -fsS \
  'http://127.0.0.1:9200/_cat/indices/tc-*?v&h=index,health,status,docs.count,store.size&s=index'
docker compose exec -T opensearch curl -fsS \
  'http://127.0.0.1:9200/_cat/aliases/tc-*?v&h=alias,index'
docker compose exec -T opensearch curl -fsS \
  'http://127.0.0.1:9200/tc-important-registry-v1/_count'
docker compose exec -T opensearch curl -fsS \
  'http://127.0.0.1:9200/tc-operation-work-v1/_count'
```

Для чтения документа по известному ID используйте `GET /<index>/_doc/<id>?realtime=true&routing=<traceId>`. Не заменяйте deterministic IDs случайными: они обеспечивают идемпотентный replay. Не выполняйте ручные изменения production-документов в демо, если ожидается последующая проверка контракта.

## 5. Запись, replay и NRT

`OpenSearchBulkExecutor` разбивает NDJSON по actions/bytes, выполняет только `create` в concrete indices и проверяет каждый item и shard result. HTTP/item/shard failures не превращаются в успех. Transport/429/503/timeout повторяются ограниченно с backoff; mapping/non-retriable errors не скрываются.

Повтор того же документа даёт 409. Он принимается только после realtime GET с тем же routing и совпадающим `content_hash`; другой payload с тем же natural ID является конфликтом. Уже принятая часть Bulk не откатывается: Kafka retry повторяет deterministic create-операции и восстанавливает остаток. Offsets фиксируются только после полного успешного ingest.

`refresh=true` на горячем пути не используется. Подтверждённая запись становится searchable после обычного refresh interval. Поэтому сразу после записи realtime GET может её видеть, а search — ещё нет. В демо refresh равен 100 мс; это не SLA и не гарантированный p95 Kafka→searchable.

Один бизнес-запрос открывает PIT с `allow_partial_pit_creation=false`, запрещает partial search и закрывает PIT через `close()`. Публичный cursor содержит только keyset position, не PIT ID.

## 6. Метрики и ручная диагностика

```bash
docker compose exec -T ingester wget -qO- \
  http://127.0.0.1:8080/actuator/prometheus
docker compose exec -T kafka /opt/kafka/bin/kafka-consumer-groups.sh \
  --bootstrap-server 127.0.0.1:9092 --describe --group tc-ingester
```

В текущем Compose `tcs.security.prometheus-allowed-cidrs=[]`, поэтому `/actuator/prometheus` у query API намеренно закрыт и не должен использоваться как готовая диагностическая команда. Для диагностики ingester доступен его внутренний endpoint; query API проверяется через `/actuator/health` и защищённые бизнес-запросы. Открытие метрик query API возможно только после явной настройки allowlist сети развёртывания.

Актуальные серии:

- `tcs_ingest_records_total{outcome="accepted"|"expired"|"dead_letter"}`;
- `tcs_ingest_spans_total`, `tcs_ingest_attributes_total`, `tcs_ingest_batch_duration_seconds`, `tcs_ingest_batch_size`;
- `tcs_opensearch_bulk_requests_total{outcome="success"}`;
- `tcs_opensearch_bulk_retries_total`, `tcs_opensearch_bulk_failures_total`;
- `tcs_opensearch_bulk_actions`, `tcs_opensearch_bulk_bytes` — distribution summaries actions/bytes;
- `tcs_partitions_ahead{backend="opensearch"}` — минимальное покрытие ordinary families в секундах;
- `tcs_partitions_dropped_total{backend="opensearch",family="span|attribute|resource"}`;
- `tcs_important_backfill_pending`, `tcs_important_backfill_traces_total`, `tcs_important_expired_total`.

Признаки для ручного расследования (Alertmanager/Grafana в стек не входят):

- растущий `dead_letter`: проверить причину в исходных DLQ headers и логах;
- рост Bulk retries/failures или отсутствие `success`: проверить OpenSearch health и migrator logs;
- `tcs_partitions_ahead=0`: проверить provisioning и maintenance до исчерпания покрытия;
- непрерывно растущий consumer lag: проверить Bulk errors, отсутствие buckets и health ingester;
- зависший `important_backfill_pending`: проверить изменившиеся правила и доступность живых ordinary indices;
- неизменно высокое число expired registry: проверить lease/fencing errors и `important.expired`.

Метрики ingest отражают успешные попытки обработки, а не уникальные документы. При replay счётчики могут расти, хотя дубликатов документов нет.

## 7. Ordinary retention

По умолчанию: `window=1h`, `partition-width=10m`, `partitions-ahead=30m`, `drop-grace=1m`, `maintenance-interval=1m`.

`OpenSearchIndexMaintainer`:

1. обеспечивает buckets от expiry boundary до `coverUntil`;
2. reconciles read aliases, исключая expired buckets;
3. получает lease и проверяет fencing перед каждым delete;
4. удаляет expired concrete indices целиком.

Expired buckets сначала исчезают из чтения. Повтор после частичного сбоя продолжается с оставшихся indices и не пересоздаёт удалённый старый bucket. `tcs_partitions_dropped_total` увеличивается только после фактического delete.

Shortened retention profile использует `deploy/demo/retention/docker-compose.retention.yml`: window 5 минут, bucket 1 минута, maintenance 5 секунд. Это функциональный drill, не production sizing.

## 8. Important registry и cleanup

`tc-important-registry-v1` хранит `first_received_at`, `last_received_at`, `expires_at`, `has_errors`, `state`, nested `rule_matches`, `deleting_since` и `deletion_fencing_token`.

После `expiresAt` maintenance переводит registry в невидимый `DELETING` с новым token, затем синхронными bounded `delete_by_query` удаляет attributes, spans, resources и только после этого registry тем же CAS token. Conflict/failure не считается успехом; повтор продолжает тот же DELETING token. Orphaned resources удаляются отдельным циклом.

Обычный replay не продлевает `expiresAt`. Новое правило выдаёт собственный срок; уменьшение retention или удаление правила не меняет уже выданный срок. Операция может сохранить important members и получить `partial=true`, когда ordinary members отсутствуют.

Проверка состояния:

```bash
docker compose exec -T opensearch curl -fsS \
  'http://127.0.0.1:9200/tc-important-registry-v1/_search?pretty&size=20&sort=expires_at:asc'
docker compose exec -T opensearch curl -fsS \
  'http://127.0.0.1:9200/tc-lease-v1/_search?pretty&size=20'
docker compose exec -T ingester wget -qO- \
  http://127.0.0.1:8080/actuator/prometheus
```

Не удаляйте registry вручную для «ускорения» cleanup: это нарушает per-trace fencing и может оставить children.

## 9. Операции и настройки

`tc-operation-v1` содержит nested members/correlations, generation, `mergedInto` и fencing token. Merge выбирает минимальный UUID winner; loser становится tombstone после успешного winner CAS. Читатели разрешают `mergedInto` и дедуплицируют winner. Conflict запускает ограниченный повтор, а не признаётся успешной записью.

`tc-operation-work-v1` хранит pending request versions, `tc-operation-checkpoint-v1` — generation/checkpoint, `tc-lease-v1` — владельца и монотонный fencing token. Проекция eventually consistent; `dataAsOf` показывает checkpoint.

`tc-settings-v1` содержит отдельные документы виджетов/правил с nested criteria, собственной domain `version` и timestamps. Update/delete используют optimistic CAS по этой версии и `_seq_no/_primary_term`. Отдельной глобальной revision нет: `ImportantRulesCache` загружает полный bounded PIT snapshot правил на каждый ingest batch.

## 10. Отложенные темы

Следующее не входит в принятый MVP и не должно считаться проверенным:

- HA, несколько узлов, replicas, production sharding и capacity planning;
- profile-M и другие performance claims;
- production TLS, credentials/RBAC и внешняя публикация OpenSearch;
- snapshot creation/restore и отчёты о восстановлении;
- PostgreSQL migration, dual write, shadow consumer и reverse export.

Демонстрационный `plugins.security.disabled: true` и `TCS_OPENSEARCH_INSECURE=true` допустимы только в изолированном стеке без публикации порта. Наличие TLS-параметров клиента не означает наличие готового production profile.
