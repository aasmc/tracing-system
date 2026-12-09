# 08 — TCS v2: модель документов OpenSearch

**Связанные документы:** [04 Хранение](04-storage-design.md) · [05 Доменная модель](05-domain-model.md) · [ER v1](../design-v1/08-er-diagrams.md)

## Обозначения

- `PK` — deterministic `_id` документа, `FK` — логическая ссылка без database constraint.
- Фигурные блоки в `erDiagram` описывают **документы OpenSearch**, а не таблицы. Связи обеспечивают adapters, а не foreign keys.
- `(bucket)` означает concrete ordinary index по `receivedAt`; остальные indices permanent.
- Произвольный OTLP JSON имеет `dynamic:false`; nested members/correlations/criteria имеют строгие mappings.

## 1. Ordinary documents

```mermaid
erDiagram
    RESOURCE ||--o{ SPAN : "resource_hash (bucket, logical)"
    SPAN ||--o{ ATTRIBUTE : "trace_id + span_id + receivedAt"

    RESOURCE {
        string _id PK "unsignedHex(resourceHash)"
        keyword resource_hash
        date_nanos received_at
        string schema_url "nullable"
        object attributes "dynamic:false"
    }

    SPAN {
        string _id PK "traceId:spanId:receivedAtEpochMillis"
        keyword trace_id
        keyword span_id
        keyword parent_span_id "nullable"
        keyword resource_hash FK
        date_nanos received_at "bucket selector"
        date_nanos start_time
        date_nanos end_time
        long duration_ns
        integer kind
        integer status_code
        keyword service_name
        keyword name
        object attributes "dynamic:false"
        object events "dynamic:false"
        object links "dynamic:false"
        keyword content_hash
    }

    ATTRIBUTE {
        string _id PK "SHA-256(natural key)"
        keyword trace_id FK
        keyword span_id FK
        keyword key
        keyword value "canonical indexed form"
        date_nanos received_at
        date_nanos start_time
        keyword content_hash
    }
```

Все три семейства используют одинаковую UTC bucket-сетку. Resource ID уникален внутри bucket; одинаковый resource в разных buckets — разные документы с независимым lifecycle.

## 2. Important registry и children

```mermaid
erDiagram
    IMPORTANT_REGISTRY ||--|{ IMPORTANT_SPAN : "trace_id"
    IMPORTANT_REGISTRY ||--|{ IMPORTANT_ATTRIBUTE : "trace_id"
    IMPORTANT_REGISTRY ||--|{ IMPORTANT_RESOURCE : "trace_id"
    IMPORTANT_SPAN }o--|| IMPORTANT_RESOURCE : "trace_id + resource_hash"

    IMPORTANT_REGISTRY {
        keyword _id PK "traceId"
        date_nanos first_received_at
        date_nanos last_received_at
        date_nanos expires_at
        boolean has_errors
        keyword state "LIVE | DELETING"
        date_nanos deleting_since "nullable"
        long deletion_fencing_token "nullable"
        nested rule_matches "rule_id, rule_name, matched_at, expires_at"
    }

    IMPORTANT_SPAN {
        string _id PK "traceId:spanId"
        keyword trace_id FK
        keyword span_id
        keyword resource_hash FK
        date_nanos start_time
        date_nanos end_time
        object attributes "dynamic:false"
        object events "dynamic:false"
        object links "dynamic:false"
    }

    IMPORTANT_ATTRIBUTE {
        string _id PK "SHA-256(traceId|spanId|key|value)"
        keyword trace_id FK
        keyword span_id FK
        keyword key
        keyword value
    }

    IMPORTANT_RESOURCE {
        string _id PK "traceId:unsignedResourceHash"
        keyword trace_id FK
        keyword resource_hash
        string schema_url "nullable"
        object attributes "dynamic:false"
    }
```

Registry управляет видимостью и сроком всего трейса. Children не имеют самостоятельного retention. `DELETING` скрывает трейс, а token запрещает прежнему writer/owner продолжить cleanup. Registry удаляется последним после children.

## 3. Settings

```mermaid
erDiagram
    SETTINGS ||--|{ CRITERION : "nested, ordered"

    SETTINGS {
        keyword _id PK "important_rule:<uuid> | analytics_widget:<uuid>"
        keyword kind "important_rule | analytics_widget"
        keyword id "UUID"
        keyword name
        keyword metric_type "TRACES | OPERATIONS | null"
        keyword definition_name "nullable"
        keyword group_by_key "nullable"
        integer position
        boolean enabled
        long version "per-document optimistic CAS"
        long retention_seconds "rules only"
        date_nanos created_at
        date_nanos updated_at
        nested criteria "position, key, value"
    }
```

Виджет и правило — отдельные документы `tc-settings-v1`. Критерии хранятся внутри владельца, а не в отдельном индексе. Каждый документ имеет собственную domain `version` и CAS по ней и `_seq_no/_primary_term`. Отдельной глобальной revision нет: `ImportantRulesCache` загружает полный bounded PIT snapshot правил на каждый ingest batch.

## 4. Operation projection и coordination

```mermaid
erDiagram
    OPERATION ||--|{ OPERATION_MEMBER : "nested"
    OPERATION ||--|{ OPERATION_CORRELATION : "nested"
    OPERATION ||--o{ OPERATION : "mergedInto tombstone"
    OPERATION_CHECKPOINT ||--|{ OPERATION : "definition generation"
    OPERATION_WORK ||--o{ OPERATION : "pending trace"
    LEASE ||--o{ OPERATION : "owner + fencing"

    OPERATION {
        keyword _id PK "operation UUID"
        keyword definition_name
        keyword definition_fingerprint
        long generation
        keyword primary_values "multi-value"
        date_nanos started_at
        date_nanos ended_at
        boolean has_errors
        boolean truncated
        boolean partial
        date_nanos important_expires_at "nullable"
        keyword merged_into "winner UUID or null"
        long fencing_token
        nested members "trace_id, trace_started_at, has_errors, is_important"
        nested correlations "trace_id, span_id, span_start, key, value"
    }

    OPERATION_WORK {
        keyword _id PK "traceId"
        long request_version
        long processed_version "nullable"
        date_nanos last_requested_at
    }

    OPERATION_CHECKPOINT {
        keyword _id PK "definitionName"
        keyword definition_fingerprint
        long generation
        date_nanos last_received_at "nullable"
        keyword last_trace_id "nullable"
        date_nanos projected_at
        long fencing_token
    }

    LEASE {
        keyword _id PK "lease name"
        keyword owner
        long fencing_token "monotonic"
        date_nanos acquired_at
        date_nanos expires_at
        date_nanos released_at "nullable"
    }
```

`OPERATION` может временно существовать как winner и `mergedInto` tombstone loser. Чтение разрешает цепочку и возвращает только winner. Checkpoint не служит high-water фильтром pending work: request/processed versions определяют незавершённую работу.

## 5. Логическая сборка представлений

```mermaid
flowchart LR
    subgraph ordinary[Ordinary aliases]
        span[span documents]
        attr[attribute documents]
        resource[resource documents]
    end
    subgraph important[Permanent important]
        registry[registry]
        ispan[important spans]
        iattr[important attributes]
        iresource[important resources]
    end
    span --> trace[TraceView + summary]
    attr --> trace
    resource --> trace
    registry --> route{unexpired important?}
    route -->|yes| ispan --> trace
    route -->|yes| iattr --> trace
    route -->|yes| iresource --> trace
    attr --> search[AND trace search]
    ispan --> importantSearch[Important search/stats]
    operation[operation + checkpoint] --> operations[BusinessOperationView]
    operation --> analytics[Exact analytics]
    trace --> operations
```

`TraceView` и `TraceSummary` не имеют отдельных summary documents: они вычисляются при чтении. Первый час ordinary и important копии не суммируются: routing выбирает один источник. После ordinary expiry используются important documents; после registry expiry трейс невидим.

## 6. Конфигурация вне документов

| Настройка | Назначение |
|---|---|
| `tcs.business-operations.definitions` | Имя, описание и ordered correlation keys операций |
| `tcs.tracing.searchable-attribute-keys` | Дополнительные searchable-ключи starter |
| `tcs.indexing.additional-keys` | Дополнительные ключи ingester для других производителей |
| `tcs.retention.*` | Ordinary window, bucket width, ahead/grace/maintenance |
| `tcs.opensearch.*` | URIs, credentials/TLS material, pool, schema prefix/refresh |

Определения операций не хранятся в settings API; они конфигурационные. Виджеты ссылаются на них по `definition_name`, и неизвестное имя отклоняется.

## 7. Retention summary

| Документы | Lifecycle |
|---|---|
| Ordinary span/attribute/resource | Concrete bucket удаляется из alias и затем целиком после retention boundary под lease |
| Important registry | `expires_at <= now` → `DELETING` → children → registry CAS delete |
| Important children | Удаляются своим registry token, не самостоятельным TTL |
| Operation | Ordinary/important cleanup учитывает member availability и `important_expires_at`; tombstones имеют grace |
| Settings | Permanent; удаляются только явным admin delete с version CAS |
| Work/checkpoint/lease | Permanent coordination documents; lifecycle управляется своими adapters |

MVP не добавляет TTL-политику, snapshot restore или HA lifecycle. Один узел и 1 shard/0 replicas — фактическая граница всех перечисленных indices.
