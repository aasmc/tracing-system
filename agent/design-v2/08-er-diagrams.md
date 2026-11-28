# 08 — TCS v2: ER Diagrams

**Related documents:** [04 Storage](04-storage-design.md) (DDL is authoritative) · [05 Domain model](05-domain-model.md) · [v1 ER diagrams](../design-v1/08-er-diagrams.md)

## Notation

- `PK` primary key, `UK` unique key, `FK` a logical reference. v2 declares **no** foreign key constraints: the referencing rows live in partitions that are dropped independently, and the insert path avoids per-row lookups (04 §4.1).
- "(P)" marks a table range-partitioned by `received_at`.
- Configuration that is not stored in the database (business operation definitions, searchable keys from configuration, retention settings) is shown in §3 for completeness.

---

## 1. Stored data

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

Keys and indexes:

| Table | Key / index | Columns | Serves |
|---|---|---|---|
| `resource` | `resource_pk` | `resource_hash` | upsert, trace view |
| `resource` | `resource_last_seen_idx` | `last_seen_at` | cleanup |
| `span` (P) | `span_uk` | `trace_id, span_id, received_at` | idempotent insert, trace by id |
| `span` (P) | `span_span_id_idx` | `span_id` | span by id |
| `trace_attribute` (P) | `trace_attribute_uk` | `key, value, trace_id, span_id, received_at` INCLUDE `start_time` | idempotent insert, attribute search, walk query 1, key skip scan |
| `trace_attribute` (P) | `trace_attribute_trace_idx` | `trace_id, key` INCLUDE `value, span_id, start_time` | walk query 2 |
| `data_partition` | `data_partition_pk`, `data_partition_name_uk` | `parent_table, lower_bound`; `partition_name` | maintenance |

---

## 2. Logical model (what the rows mean)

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

- **TRACE** and **BUSINESS_OPERATION** have no table: both are computed from `span` and `trace_attribute` (02 ADR-04, ADR-06).
- **SEARCHABLE_VALUE** is a `trace_attribute` row.
- **SPAN_EVENT** and **SPAN_LINK** are elements of `span.events` / `span.links`. Links are shown in the trace view; v2 does not index them (no "related traces by link" query).

---

## 3. Configuration (not in the database)

```mermaid
erDiagram
    TCS_QUERY_CONFIGURATION ||--|{ BUSINESS_OPERATION_DEFINITION : "tcs.business-operations.definitions"
    BUSINESS_OPERATION_DEFINITION ||--|{ CORRELATION_KEY : keys
    TCS_INGEST_CONFIGURATION ||--o{ ADDITIONAL_SEARCHABLE_KEY : "tcs.indexing.additional-keys"
    STARTER_CONFIGURATION ||--o{ STARTER_SEARCHABLE_KEY : "management.otlp.tracing.searchable-attribute-keys"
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

## 4. Partitioning and retention summary

| Table | Partitioned | Partition key | Width | Kept | Removed by |
|---|---|---|---|---|---|
| `span` | yes | `received_at` | `partition-width` (10 min) | until the partition ends `window + grace` ago (60–71 min) | `tc.drop_partitions_ending_before` |
| `trace_attribute` | yes | `received_at` | same | same | same |
| `resource` | no | — | — | while referenced by a live partition (`last_seen_at` rule, 04 §7.3) | `tc.delete_resources_last_seen_before` |
| `data_partition` | no | — | — | one row per live partition | the drop function |

v1 tables that no longer exist in v2: `trace_summary`, `span_link`, `trace_enrichment`, `trace_correlation`, `correlation_value`, `business_operation`, all digest tables, all configuration and dictionary tables (`attribute_key`, `indexed_attribute`, `service`, `span_name`, `instrumentation_scope`, `retention_policy`, `config_revision`, enrichment and Kafka connection tables).
