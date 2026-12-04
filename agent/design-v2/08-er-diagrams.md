# 08 — TCS v2: ER-диаграммы

**Связанные документы:** [04 Хранение](04-storage-design.md) (DDL является авторитетным источником) · [05 Доменная модель](05-domain-model.md) · [ER-диаграммы v1](../design-v1/08-er-diagrams.md)

## Обозначения

- `PK` — первичный ключ, `UK` — уникальный ключ, `FK` — логическая ссылка. В v2 **не** объявлены ограничения внешнего ключа: ссылающиеся строки находятся в партициях, удаляемых независимо, а путь вставки избегает поиска на строку (04 §4.1).
- «(P)» обозначает таблицу с range-партиционированием по `received_at`.
- Конфигурация, не хранимая в базе данных (определения бизнес-операций, searchable-ключи из конфигурации, настройки retention), для полноты показана в §3.

---

## 1. Хранимые данные

```mermaid
erDiagram
    RESOURCE ||--o{ SPAN : "resource_hash (logical)"
    SPAN ||--o{ TRACE_ATTRIBUTE : "trace_id, span_id, received_at (logical)"
    DATA_PARTITION ||--|| SPAN_PARTITION : "describes"
    DATA_PARTITION ||--|| TRACE_ATTRIBUTE_PARTITION : "describes"

    RESOURCE {
        bigint resource_hash PK "first 8 bytes of SHA-256"
        timestamptz first_seen_at
        timestamptz last_seen_at "drives cleanup"
        text schema_url
        jsonb attributes "service.name, host.name, …"
    }

    SPAN {
        timestamptz received_at UK "Kafka record timestamp; partition key (P)"
        timestamptz start_time "microseconds"
        bigint span_id UK
        bigint duration_ns
        bigint parent_span_id "NULL for a root"
        bigint resource_hash FK
        uuid trace_id UK
        int flags
        smallint kind "OTLP SpanKind"
        smallint status_code "0 UNSET, 1 OK, 2 ERROR"
        text service_name
        text name
        text scope_name
        text scope_version
        text status_message
        text trace_state
        jsonb dropped_counts
        jsonb scope_attributes
        jsonb attributes
        jsonb events
        jsonb links
    }

    TRACE_ATTRIBUTE {
        timestamptz received_at UK "partition key (P)"
        timestamptz start_time "span start; INCLUDE column"
        bigint span_id UK
        uuid trace_id UK
        text key UK "COLLATE C"
        text value UK "canonical text, COLLATE C"
    }

    DATA_PARTITION {
        timestamptz lower_bound PK
        timestamptz upper_bound
        text parent_table PK "span | trace_attribute"
        text partition_name UK
    }

    SPAN_PARTITION {
        text name "span_pYYYYMMDDtHHMMSS"
    }

    TRACE_ATTRIBUTE_PARTITION {
        text name "trace_attribute_pYYYYMMDDtHHMMSS"
    }
```

Ключи и индексы:

| Таблица | Ключ / индекс | Столбцы | Обслуживает |
|---|---|---|---|
| `resource` | `resource_pk` | `resource_hash` | Upsert, представление трейса |
| `resource` | `resource_last_seen_idx` | `last_seen_at` | Очистку |
| `span` (P) | `span_uk` | `trace_id, span_id, received_at` | Идемпотентную вставку, трейс по id |
| `span` (P) | `span_span_id_idx` | `span_id` | Спан по id |
| `trace_attribute` (P) | `trace_attribute_uk` | `key, value, trace_id, span_id, received_at` INCLUDE `start_time` | Идемпотентную вставку, поиск по атрибутам, запрос обхода 1, skip scan ключей |
| `trace_attribute` (P) | `trace_attribute_trace_idx` | `trace_id, key` INCLUDE `value, span_id, start_time` | Запрос обхода 2 |
| `data_partition` | `data_partition_pk`, `data_partition_name_uk` | `parent_table, lower_bound`; `partition_name` | Обслуживание |

---

## 2. Логическая модель (значение строк)

```mermaid
erDiagram
    TRACE ||--|{ SPAN : "has (assembled at read time)"
    SPAN }o--|| RESOURCE : "emitted by"
    SPAN ||--o{ SEARCHABLE_VALUE : "indexed as"
    SPAN ||--o{ SPAN_EVENT : "contains (jsonb)"
    SPAN ||--o{ SPAN_LINK : "contains (jsonb)"
    SPAN_LINK }o--o| SPAN : "points to (another trace, may be absent)"
    BUSINESS_OPERATION ||--|{ TRACE : "groups (computed)"
    BUSINESS_OPERATION }o--|| BUSINESS_OPERATION_DEFINITION : "instance of"
    BUSINESS_OPERATION_DEFINITION ||--|{ CORRELATION_KEY : "lists (ordered; first = primary)"
    SEARCHABLE_VALUE }o--o| CORRELATION_KEY : "key matches"

    TRACE {
        uuid trace_id
    }
    SPAN {
        uuid trace_id
        bigint span_id
    }
    RESOURCE {
        bigint resource_hash
    }
    SEARCHABLE_VALUE {
        text key
        text value
    }
    SPAN_EVENT {
        text name
        text time
    }
    SPAN_LINK {
        text trace_id
        text span_id
    }
    BUSINESS_OPERATION {
        text definition
        text primary_values
        boolean truncated
    }
    BUSINESS_OPERATION_DEFINITION {
        text name "configuration"
    }
    CORRELATION_KEY {
        text key "configuration"
        int position
    }
```

- **TRACE** и **BUSINESS_OPERATION** не имеют таблицы: оба вычисляются из `span` и `trace_attribute` (02 ADR-04, ADR-06).
- **SEARCHABLE_VALUE** — строка `trace_attribute`.
- **SPAN_EVENT** и **SPAN_LINK** — элементы `span.events` / `span.links`. Связи показываются в представлении трейса; v2 не индексирует их (нет запроса «связанные трейсы по link»).

---

## 3. Конфигурация (не в базе данных)

```mermaid
erDiagram
    TCS_QUERY_CONFIGURATION ||--|{ BUSINESS_OPERATION_DEFINITION : "tcs.business-operations.definitions"
    BUSINESS_OPERATION_DEFINITION ||--|{ CORRELATION_KEY : keys
    TCS_INGEST_CONFIGURATION ||--o{ ADDITIONAL_SEARCHABLE_KEY : "tcs.indexing.additional-keys"
    STARTER_CONFIGURATION ||--o{ STARTER_SEARCHABLE_KEY : "tcs.tracing.searchable-attribute-keys"
    TCS_INGEST_CONFIGURATION ||--|| RETENTION_SETTINGS : "tcs.retention"

    TCS_QUERY_CONFIGURATION {
        int max_traces
        int max_rounds
    }
    BUSINESS_OPERATION_DEFINITION {
        text name UK
        text description
    }
    CORRELATION_KEY {
        text key
        int position "0 = primary"
    }
    TCS_INGEST_CONFIGURATION {
        int max_value_length
        int max_values_per_span
    }
    ADDITIONAL_SEARCHABLE_KEY {
        text key
    }
    STARTER_CONFIGURATION {
        text topic
    }
    STARTER_SEARCHABLE_KEY {
        text key
    }
    RETENTION_SETTINGS {
        interval window "1 h"
        interval partition_width "10 min"
        interval partitions_ahead "30 min"
        interval drop_grace "1 min"
        interval drop_lock_timeout "2 s"
        interval resource_refresh_interval "10 min"
    }
```

---

## 4. Сводка партиционирования и retention

| Таблица | Партиционирована | Ключ партиции | Ширина | Хранится | Удаляется |
|---|---|---|---|---|---|
| `span` | Да | `received_at` | `partition-width` (10 мин) | Пока партиция не закончится `window + grace` назад (60–71 мин) | `tc.drop_partitions_ending_before` |
| `trace_attribute` | Да | `received_at` | Так же | Так же | Так же |
| `resource` | Нет | — | — | Пока на него ссылается живая партиция (правило `last_seen_at`, 04 §7.3) | `tc.delete_resources_last_seen_before` |
| `data_partition` | Нет | — | — | Одна строка на живую партицию | Функцией drop |

Таблицы v1, которых больше нет в v2: `trace_summary`, `span_link`, `trace_enrichment`, `trace_correlation`, `correlation_value`, `business_operation`, все таблицы digest, все таблицы конфигурации и словарей (`attribute_key`, `indexed_attribute`, `service`, `span_name`, `instrumentation_scope`, `retention_policy`, `config_revision`, таблицы обогащения и подключений Kafka).
