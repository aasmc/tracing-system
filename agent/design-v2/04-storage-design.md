# 04 — TCS v2: Storage Design (PostgreSQL 18)

**Related documents:** [02 High-level design](02-high-level-design.md) · [03 Low-level design](03-low-level-design.md) · [08 ER diagrams](08-er-diagrams.md) · [v1 storage design](../design-v1/04-storage-design.md)

Contents:

1. Why PostgreSQL 18 (still)
2. Storage principles
3. Workload
4. DDL (Liquibase, schema `tc`)
5. Data encoding: OTLP to rows
6. Write path
7. Partition management and retention
8. Read path
9. Capacity planning
10. Benchmark plan
11. PostgreSQL configuration
12. Roles and grants
13. High availability and backup

---

## 1. Why PostgreSQL 18 (still)

- It is the required primary store.
- One hour of data at profile M is ≈ 76 GB on average and ≈ 226 GB in a peak hour (§9). That is a comfortable single-node working set, unlike v1's 20 TB.
- Declarative range partitioning with per-partition indexes makes retention a `DROP TABLE`, with no `DELETE`, no bloat and no vacuum debt.
- `INSERT … SELECT FROM unnest(…) ON CONFLICT DO NOTHING` gives idempotent bulk writes in one statement per table.
- 18 brings asynchronous I/O for sequential and bitmap heap scans and B-tree skip scan; both help the read queries but are not required.

---

## 2. Storage principles

1. **Partition by the Kafka record timestamp** (`received_at`), never by `now()` (it changes on replay) and never by span start time (skewed producer clocks, long spans) (02 ADR-03).
2. **Every unique key contains `received_at`**, so it can be enforced on the partitioned parent, and a replay of the same record conflicts with the existing row.
3. **Retention drops partitions.** No `DELETE` on span data.
4. **Index only what queries need:** trace id, span id, and `(key, value)` of searchable attributes. No GIN on span attributes.
5. **Store the resource once** (≈ 700 B) per distinct resource, not once per span.
6. **Natural ids:** `uuid` for the 16-byte trace id, `bigint` for the 8-byte span id, `bigint` for the resource hash. No generated ids.
7. **Columns ordered by alignment** (8-byte, 16-byte `uuid`, 4-byte, 2-byte, variable), as in v1, so rows carry no padding.
8. **No hard-coded limits** in CHECK constraints or functions. Partition width, retention, lock timeout and value length come from configuration. Only external formats are checked (non-zero ids, OTLP enum ranges).

---

## 3. Workload

| Operation | Rate (profile M) | Shape |
|---|---|---|
| Span insert | 20 000/s avg, 60 000/s peak | Append into the newest one or two partitions; ≈ 6–40 statements/s (one per table per poll batch per consumer) |
| Attribute index insert | ≈ 5 000 rows/s avg, 15 000 peak | Same |
| Resource upsert | A few rows/s | Mostly cache hits in the ingester |
| Trace by id | Interactive, ≤ 50/s | Index lookup in ≤ 8 partitions |
| Span by id | ≤ 10/s | Index lookup in ≤ 8 partitions |
| Attribute search | ≤ 20/s | Index range scans + grouping + summaries for ≤ 100 traces |
| Business operation walk | ≤ 10/s | 2–3 rounds × 2 small index queries |
| Partition create / drop | Once a minute (create), once per partition width (drop) | DDL under a short lock timeout |

---

## 4. DDL (Liquibase, schema `tc`)

Since v1 was never deployed, the v2 changelog **replaces** the v1 files (`001-control-plane-and-dictionaries.sql`, `002-partitioned-data-tables.sql`, `003-seed.sql`). The conventions stay:

- Formatted SQL changelogs in `tc-schema-changelog`, one file per topic, included from `db.changelog-master.yaml`.
- Applied changesets never change; fixes are new changesets.
- `900-grants.sql` is `runOnChange` and is always the last include.
- The schema `tc` and the login roles are created by infrastructure code before the migrator runs.

```yaml
# db.changelog-master.yaml
databaseChangeLog:
  - include: { file: changes/001-data-tables.sql, relativeToChangelogFile: true }
  - include: { file: changes/002-partition-functions.sql, relativeToChangelogFile: true }
  - include: { file: changes/900-grants.sql, relativeToChangelogFile: true }
```

### 4.1 `001-data-tables.sql`

```sql
--liquibase formatted sql

-- Data tables. span and trace_attribute are partitioned by received_at, the Kafka record timestamp, which is the
-- same on every replay of a record. Partitions are created and dropped by tc.ensure_partitions and
-- tc.drop_partitions_ending_before, never by Liquibase. Indexes declared on a parent exist on every partition.

--changeset tc:001-01-resource
-- One row per distinct OTLP resource. Not partitioned: there are a few thousand rows at most.
CREATE TABLE tc.resource (
    resource_hash bigint      NOT NULL,   -- first 8 bytes of SHA-256 over the encoded resource and its schema URL
    first_seen_at timestamptz NOT NULL,
    last_seen_at  timestamptz NOT NULL,   -- latest received_at of a span using it, kept within the refresh interval
    schema_url    text        NULL,
    attributes    jsonb       NOT NULL,
    CONSTRAINT resource_pk PRIMARY KEY (resource_hash)
);
CREATE INDEX resource_last_seen_idx ON tc.resource (last_seen_at);

--changeset tc:001-02-span
CREATE TABLE tc.span (
    received_at      timestamptz NOT NULL,   -- Kafka record timestamp; partition key
    start_time       timestamptz NOT NULL,   -- span start, microseconds (the wire value is cut from nanoseconds)
    span_id          bigint      NOT NULL,
    duration_ns      bigint      NOT NULL,   -- exact: end nanos - start nanos
    parent_span_id   bigint      NULL,       -- NULL for a root span
    resource_hash    bigint      NOT NULL,   -- resource.resource_hash (no foreign key: partitions outlive nothing)
    trace_id         uuid        NOT NULL,
    flags            int         NOT NULL,   -- OTLP Span.flags: W3C trace flags in the low byte, remote-parent bits
    kind             smallint    NOT NULL,   -- OTLP SpanKind 0 UNSPECIFIED … 5 CONSUMER
    status_code      smallint    NOT NULL,   -- 0 UNSET, 1 OK, 2 ERROR
    service_name     text        NOT NULL,   -- resource attribute service.name, copied for summaries
    name             text        NOT NULL,
    scope_name       text        NOT NULL,
    scope_version    text        NULL,
    status_message   text        STORAGE MAIN COMPRESSION lz4 NULL,
    trace_state      text        NULL,
    dropped_counts   jsonb       NULL,       -- only when the producer dropped attributes, events or links
    scope_attributes jsonb       NULL,
    attributes       jsonb       STORAGE MAIN COMPRESSION lz4 NOT NULL DEFAULT '{}'::jsonb,
    events           jsonb       STORAGE MAIN COMPRESSION lz4 NULL,
    links            jsonb       STORAGE MAIN COMPRESSION lz4 NULL,
    -- serves trace-by-id lookups and makes a replayed record insert nothing
    CONSTRAINT span_uk          UNIQUE (trace_id, span_id, received_at),
    CONSTRAINT span_span_id_ck  CHECK (span_id <> 0),
    CONSTRAINT span_duration_ck CHECK (duration_ns >= 0),
    CONSTRAINT span_kind_ck     CHECK (kind BETWEEN 0 AND 5),
    CONSTRAINT span_status_ck   CHECK (status_code BETWEEN 0 AND 2)
) PARTITION BY RANGE (received_at);
CREATE INDEX span_span_id_idx ON tc.span (span_id);

--changeset tc:001-03-trace-attribute
-- Search index: one row per searchable attribute value per span.
CREATE TABLE tc.trace_attribute (
    received_at timestamptz NOT NULL,   -- same as the span's; partition key
    start_time  timestamptz NOT NULL,   -- the span's start, for ordering and time filters
    span_id     bigint      NOT NULL,
    trace_id    uuid        NOT NULL,
    key         text        COLLATE "C" NOT NULL,
    value       text        COLLATE "C" NOT NULL,   -- canonical text form (§5.3); length limited by configuration
    CONSTRAINT trace_attribute_uk UNIQUE (key, value, trace_id, span_id, received_at) INCLUDE (start_time)
) PARTITION BY RANGE (received_at);
CREATE INDEX trace_attribute_trace_idx ON tc.trace_attribute (trace_id, key) INCLUDE (value, span_id, start_time);

--changeset tc:001-04-data-partition
-- Bookkeeping of the partitions created by tc.ensure_partitions, so their bounds are known without parsing
-- pg_class.relpartbound.
CREATE TABLE tc.data_partition (
    lower_bound    timestamptz NOT NULL,
    upper_bound    timestamptz NOT NULL,
    parent_table   text        NOT NULL,
    partition_name text        NOT NULL,
    CONSTRAINT data_partition_pk       PRIMARY KEY (parent_table, lower_bound),
    CONSTRAINT data_partition_name_uk  UNIQUE (partition_name),
    CONSTRAINT data_partition_bound_ck CHECK (upper_bound > lower_bound)
);
```

Notes:

- `COLLATE "C"` on `key` and `value`: byte-wise comparison, smaller and faster B-tree, and equality search does not need linguistic ordering.
- No foreign key from `span.resource_hash` to `resource`: a foreign key on a partitioned insert path costs a lookup per row, and the read path tolerates a missing resource (§7.3).
- `STORAGE MAIN COMPRESSION lz4` keeps large attribute maps compressed inline instead of in TOAST, so reading a trace rarely needs a TOAST lookup per span (kept from v1).

### 4.2 `002-partition-functions.sql`

```sql
--liquibase formatted sql

-- Partition maintenance. The functions run with the owner's rights (SECURITY DEFINER), so the ingester role can
-- create and drop partitions without owning the tables. search_path is pinned to prevent object hijacking.

--changeset tc:002-01-ensure-partitions splitStatements:false
CREATE FUNCTION tc.ensure_partitions(p_from timestamptz, p_until timestamptz, p_width interval)
    RETURNS integer
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
    v_parent        text;
    v_lower         timestamptz;
    v_upper         timestamptz;
    v_covered_until timestamptz;
    v_next_lower    timestamptz;
    v_name          text;
    v_created       integer := 0;
BEGIN
    IF p_width <= interval '0' THEN
        RAISE EXCEPTION 'partition width must be positive, got %', p_width;
    END IF;
    FOREACH v_parent IN ARRAY ARRAY['span', 'trace_attribute'] LOOP
        -- forget partitions whose table no longer exists (dropped by hand), so their range is created again
        DELETE FROM tc.data_partition d
        WHERE d.parent_table = v_parent AND to_regclass(format('tc.%I', d.partition_name)) IS NULL;
        v_lower := date_bin(p_width, p_from, timestamptz '2000-01-01 00:00:00+00');
        WHILE v_lower < p_until LOOP
            -- a range already covered (possibly with an older width) is skipped
            SELECT upper_bound INTO v_covered_until FROM tc.data_partition
            WHERE parent_table = v_parent AND lower_bound <= v_lower AND upper_bound > v_lower;
            IF FOUND THEN
                v_lower := v_covered_until;
                CONTINUE;
            END IF;
            -- never overlap the next existing partition
            SELECT min(lower_bound) INTO v_next_lower FROM tc.data_partition
            WHERE parent_table = v_parent AND lower_bound > v_lower;
            v_upper := least(v_lower + p_width, coalesce(v_next_lower, 'infinity'));
            v_name  := format('%s_p%s', v_parent, to_char(v_lower AT TIME ZONE 'UTC', 'YYYYMMDD"t"HH24MISSUS'));
            -- CREATE … PARTITION OF would take ACCESS EXCLUSIVE on the parent and wait behind every reader and open
            -- insert; CREATE + ATTACH takes only SHARE UPDATE EXCLUSIVE, which conflicts with neither.
            -- Partitions are insert-only and short-lived, so autovacuum is off for them.
            EXECUTE format('CREATE TABLE tc.%I (LIKE tc.%I INCLUDING DEFAULTS INCLUDING CONSTRAINTS INCLUDING STORAGE'
                           ' INCLUDING COMPRESSION) WITH (autovacuum_enabled = off)', v_name, v_parent);
            EXECUTE format('ALTER TABLE tc.%I ATTACH PARTITION tc.%I FOR VALUES FROM (%L) TO (%L)',
                           v_parent, v_name, v_lower, v_upper);
            INSERT INTO tc.data_partition (lower_bound, upper_bound, parent_table, partition_name)
            VALUES (v_lower, v_upper, v_parent, v_name);
            v_created := v_created + 1;
            v_lower := v_upper;
        END LOOP;
    END LOOP;
    RETURN v_created;
END
$$;

--changeset tc:002-02-drop-partitions splitStatements:false
CREATE FUNCTION tc.drop_partitions_ending_before(p_bound timestamptz, p_lock_timeout interval)
    RETURNS integer
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
    v_partition record;
    v_dropped   integer := 0;
BEGIN
    PERFORM set_config('lock_timeout', (extract(epoch FROM p_lock_timeout) * 1000)::bigint || 'ms', true);
    FOR v_partition IN
        SELECT parent_table, partition_name FROM tc.data_partition
        WHERE upper_bound <= p_bound ORDER BY lower_bound
    LOOP
        EXECUTE format('DROP TABLE IF EXISTS tc.%I', v_partition.partition_name);
        DELETE FROM tc.data_partition WHERE partition_name = v_partition.partition_name;
        v_dropped := v_dropped + 1;
    END LOOP;
    RETURN v_dropped;
END
$$;

--changeset tc:002-03-delete-resources splitStatements:false
CREATE FUNCTION tc.delete_resources_last_seen_before(p_bound timestamptz)
    RETURNS integer
    LANGUAGE sql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
AS $$
    WITH deleted AS (DELETE FROM tc.resource WHERE last_seen_at < p_bound RETURNING 1)
    SELECT count(*)::integer FROM deleted;
$$;

--changeset tc:002-04-analyze-data-tables splitStatements:false
-- Planner statistics for the parents and every partition. A non-owner cannot ANALYZE them: PostgreSQL only warns
-- and skips the table, and MAINTAIN on a parent does not cover its partitions.
CREATE FUNCTION tc.analyze_data_tables()
    RETURNS void
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    ANALYZE tc.span, tc.trace_attribute;
END
$$;
```

**Deviation (Phase 0 spike 0-16).** `tc.analyze_data_tables()` is new. Without it the statistics refresh of §7.4 silently does nothing when run as `tc_ingester`.

All interval arguments of the partition functions must be fixed numbers of seconds (the Java adapters pass `make_interval(secs => …)`); calendar intervals (months, or days across a DST change in a non-UTC session) would misalign the partition grid.

### 4.3 `900-grants.sql`

```sql
--changeset tc:900-01-grants runOnChange:true
REVOKE ALL ON SCHEMA tc FROM PUBLIC;
REVOKE EXECUTE ON ALL FUNCTIONS IN SCHEMA tc FROM PUBLIC;
ALTER DEFAULT PRIVILEGES FOR ROLE tc_owner REVOKE EXECUTE ON FUNCTIONS FROM PUBLIC;
GRANT USAGE ON SCHEMA tc TO tc_ingester, tc_query;

-- tc_ingester
GRANT SELECT, INSERT, UPDATE (last_seen_at) ON tc.resource TO tc_ingester;
GRANT INSERT ON tc.span, tc.trace_attribute TO tc_ingester;
GRANT SELECT ON tc.data_partition TO tc_ingester;
GRANT EXECUTE ON FUNCTION tc.ensure_partitions(timestamptz, timestamptz, interval),
                          tc.drop_partitions_ending_before(timestamptz, interval),
                          tc.delete_resources_last_seen_before(timestamptz),
                          tc.analyze_data_tables() TO tc_ingester;

-- tc_query
GRANT SELECT ON tc.resource, tc.span, tc.trace_attribute, tc.data_partition TO tc_query;
```

`INSERT … ON CONFLICT DO NOTHING` needs only `INSERT`. `ON CONFLICT DO UPDATE` on `resource` needs `SELECT` and `UPDATE` on the updated column.

---

## 5. Data encoding: OTLP to rows

### 5.1 Identifiers and time

| OTLP field | Column | Encoding |
|---|---|---|
| `trace_id` (16 bytes) | `trace_id uuid` | The 16 bytes as a UUID (most significant first); displayed as 32 hex characters without dashes |
| `span_id` (8 bytes) | `span_id bigint` | Big-endian signed `long` |
| `parent_span_id` (0/8 bytes) | `parent_span_id bigint NULL` | NULL when empty |
| `start_time_unix_nano` | `start_time timestamptz` | Truncated to microseconds in Java (`Instant.truncatedTo(MICROS)`) before binding |
| `end − start` | `duration_ns bigint` | Exact |
| Kafka record timestamp (ms) | `received_at timestamptz` | Exact |

Cutting start times to microseconds keeps the row small and readable with SQL time functions; ordering of sibling spans that start in the same microsecond falls back to `span_id`. **Deviation (Phase 0 spike 0-12):** a bound value with nanoseconds is *rounded* by PostgreSQL (`.118456789` → `.118457`), so the ingester truncates explicitly to get the documented result.

**Session time zone.** Every TCS connection sets `SET TIME ZONE 'UTC'` in Hikari's `connection-init-sql`. The JDBC URL option `options=-c TimeZone=UTC` does **not** work: PgJDBC sends the JVM's default zone at connection start and it wins (spike 0-12). `timestamptz` values are absolute either way; the session zone matters for text rendering and for any SQL that derives dates or names from timestamps.

### 5.2 Attributes, events, links

Attribute maps (`span.attributes`, `resource.attributes`, `scope_attributes`, event and link attributes) are JSON objects key → value with **native JSON types**:

| `AnyValue` | JSON |
|---|---|
| `string_value` | string |
| `bool_value` | `true` / `false` |
| `int_value` | integer number (jsonb `numeric` is exact for int64) |
| `double_value` | number with a fraction or exponent (`3.0`, not `3`); `NaN` and infinities as the strings `"NaN"`, `"Infinity"`, `"-Infinity"` |
| `array_value` | array |
| `kvlist_value` | `{"$kvlist": {...}}` |
| `bytes_value` | `{"$bytes": "<base64>"}` |

`events`: `[{"time": "<ISO-8601 with nanos>", "name": "…", "attributes": {…}, "dropped": n}]`.
`links`: `[{"traceId": "<hex>", "spanId": "<hex>", "traceState": "…", "attributes": {…}, "dropped": n}]`.
`dropped_counts`: `{"attributes": n, "events": n, "links": n}`, only when one is non-zero.

**Deviation (Phase 3 review).** Kvlist values are tagged as `{"$kvlist": {...}}` (top-level attribute maps stay plain objects). The tag makes the encoding unambiguous: a user kvlist whose sole key is `$bytes` or `$kvlist` round-trips as a kvlist, never as bytes or an unwrapped map; untagged objects written before this change still read as kvlists.

**Deviation (Phase 2).** Link objects carry no `flags` member: the domain model keeps no link flags, so there is nothing to store. An `AnyValue` with no field set (`EmptyValue` in 05 §3.3) is stored as JSON `null`; the table above has no row for it. Both forms are pinned by the encodings tests of `tc-persistence`.

The query API maps these back to typed `AttributeView`s (03 §4.4); `int` vs `double` is distinguished by the presence of a fraction or exponent.

### 5.3 Values in `trace_attribute`

A span attribute is indexed when its key is searchable for the record (03 §3.7). Its canonical text:

| Type | Text |
|---|---|
| string | as is |
| bool | `true` / `false` |
| int | decimal, no leading zeros, `-` for negatives |
| double | Java `Double.toString` (`3.0`, `1.0E-5`) |
| array | one row per scalar element |
| kvlist, bytes | not indexed |

The query API applies the same canonicalisation to search input (`attr.attempt=3` is looked up as `3`; for a double attribute the user types `3.0`). Values longer than `tcs.indexing.max-value-length` are not indexed.

### 5.4 Resource hash

`resource_hash` = first 8 bytes (big-endian) of SHA-256 over `Resource.toByteArray()` followed by the UTF-8 schema URL. For a few thousand distinct resources the collision probability is ≈ 10⁻¹² (birthday bound for 2⁶⁴). Protobuf serialisation of the same SDK resource is stable across records because the SDK emits attributes in a fixed order; if two encodings of one logical resource differ, the result is a duplicate row, never a wrong one.

---

## 6. Write path

### 6.1 Transaction per poll batch

```text
BEGIN
  INSERT INTO tc.resource …   ON CONFLICT (resource_hash) DO UPDATE …   -- only hashes not fresh in the cache
  INSERT INTO tc.span …       ON CONFLICT DO NOTHING
  INSERT INTO tc.trace_attribute … ON CONFLICT DO NOTHING
COMMIT
-- then the listener container commits the Kafka offsets
```

`synchronous_commit = on` (default). With asynchronous replication this waits only for the local WAL flush.

### 6.2 Resource upsert

```sql
INSERT INTO tc.resource (resource_hash, first_seen_at, last_seen_at, schema_url, attributes)
SELECT r.hash, r.seen_at, r.seen_at, r.schema_url, r.attributes
FROM unnest(:hashes::bigint[], :seen_at::timestamptz[], :schema_urls::text[], :attributes::jsonb[])
     AS r(hash, seen_at, schema_url, attributes)
ON CONFLICT (resource_hash) DO UPDATE
    SET last_seen_at = EXCLUDED.last_seen_at
    WHERE tc.resource.last_seen_at < EXCLUDED.last_seen_at;
```

`seen_at` is the newest `received_at` of the resource's spans in the batch. The `WHERE` prevents a replay of old records from moving `last_seen_at` backwards and skips no-op updates.

### 6.3 Span insert

```sql
INSERT INTO tc.span (received_at, start_time, span_id, duration_ns, parent_span_id, resource_hash, trace_id, flags,
                     kind, status_code, service_name, name, scope_name, scope_version, status_message, trace_state,
                     dropped_counts, scope_attributes, attributes, events, links)
SELECT *
FROM unnest(:received_at::timestamptz[], :start_time::timestamptz[], :span_id::bigint[], :duration_ns::bigint[],
            :parent_span_id::bigint[], :resource_hash::bigint[], :trace_id::uuid[], :flags::int[],
            :kind::smallint[], :status_code::smallint[], :service_name::text[], :name::text[],
            :scope_name::text[], :scope_version::text[], :status_message::text[], :trace_state::text[],
            :dropped_counts::jsonb[], :scope_attributes::jsonb[], :attributes::jsonb[], :events::jsonb[],
            :links::jsonb[])
ON CONFLICT DO NOTHING;
```

Arrays are bound with `Connection.createArrayOf`; JSON columns are bound as `text[]` and cast to `jsonb[]`. PostgreSQL routes each row to its partition. A row whose `received_at` has no partition fails the statement with SQLSTATE `23514`; the ingester then creates partitions and retries (03 §3.10).

### 6.4 Attribute insert

```sql
INSERT INTO tc.trace_attribute (received_at, start_time, span_id, trace_id, key, value)
SELECT *
FROM unnest(:received_at::timestamptz[], :start_time::timestamptz[], :span_id::bigint[], :trace_id::uuid[],
            :key::text[], :value::text[])
ON CONFLICT DO NOTHING;
```

### 6.5 Why the writes are replay-safe

- A replayed record has the same `received_at` (Kafka timestamp), trace id and span id, so `span_uk` and `trace_attribute_uk` conflict and nothing is inserted.
- `resource` is an upsert with a monotonic `last_seen_at`.
- There are no database-maintained counters or derived rows (no `trace_summary`, 02 ADR-04), so replay cannot double-write them. Processing metrics live outside the database and deliberately count committed delivery attempts (03 §3.11).

---

## 7. Partition management and retention

### 7.1 Bounds and names

- Width `w` = `tcs.retention.partition-width` (default 10 min); bounds are aligned with `date_bin(w, t, '2000-01-01 UTC')`.
- Names: `span_p20261128t101000000000`, `trace_attribute_p20261128t101000000000` (lower bound, UTC, including six microsecond digits).
- After a width change, ranges already covered keep their partitions and bounds until they are dropped; new partitions use the new width and are cut short where they would overlap an existing partition.
- A partition table dropped by hand is detected (`to_regclass` is `NULL`), its bookkeeping row is removed, and its range is created again on the next call (M-05).

### 7.2 Timeline (defaults: window 1 h, width 10 min, ahead 30 min, grace 1 min)

```text
now = 10:47
expiry boundary       = date_bin(10m, now − 1h)          = 09:40   records with received_at < 09:40 are skipped
drop boundary         = min(now − 1h − 1m, expiry boundary) = 09:40   partitions ending ≤ 09:40 are dropped
                                                                     → [09:30, 09:40) dropped; [09:40, 09:50) kept
created up to         = now + 30m                         = 11:17   → partitions up to [11:10, 11:20)
resource delete bound = drop boundary − refresh interval = 09:30
```

So a span lives at least 60 min and at most 70 min (+ grace). Because the expiry boundary lies at or after the end of every droppable partition (09:40 ≥ 09:40), the ingester never inserts into a partition the maintainer is about to drop (05 §3.5).

### 7.3 Resource cleanup

The ingester upserts a resource again whenever its spans' `received_at` has moved more than `resource-refresh-interval` (default 10 min) past the stored `last_seen_at` (03 §3.8). Therefore every live span's resource has `last_seen_at > span.received_at − refresh interval`. Deleting resources with `last_seen_at < drop boundary − refresh interval` removes only resources whose spans are all in dropped partitions. The trace view uses a `LEFT JOIN`-style lookup, so a missing resource (e.g. after a manual cleanup) degrades to "resource unavailable" instead of failing.

### 7.4 Vacuum

Partitions are insert-only and dropped within ≈ 70 min, so autovacuum is disabled per partition: it would only re-read freshly written pages. Two consequences are handled explicitly:

- **Visibility map / index-only scans.** Without vacuum, index-only scans on `trace_attribute` must visit the heap. Accepted: the heap pages are hot in cache. If the benchmark shows a gain, the maintainer can `VACUUM (FREEZE false)` each partition once after it stops receiving writes.
- **Statistics.** Auto-analyze is off together with autovacuum, so the planner has statistics only from explicit runs. The maintainer calls `tc.analyze_data_tables()` after each drop, i.e. once per partition width; it analyzes the parents and every partition (cheap: sampling).
- **Transaction id wraparound** is not a concern: no row lives longer than ≈ 70 min.
- `tc.resource` keeps autovacuum on (it gets updates and deletes).

### 7.5 Locks

**Creating** a partition with `CREATE TABLE … PARTITION OF` takes `ACCESS EXCLUSIVE` on the parent, so it would wait behind any reader or open insert transaction and queue all later inserts behind itself. `tc.ensure_partitions` therefore creates a standalone table and then runs `ATTACH PARTITION`, which takes only `SHARE UPDATE EXCLUSIVE` on the parent and conflicts with neither reads nor inserts; the attach builds the parent's indexes on the empty table and validates the bound by scanning it, both instant (Phase 0 spike 0-13).

`DROP TABLE` of a partition takes an `ACCESS EXCLUSIVE` lock on the partition and on the parent, held until the calling transaction commits (spike 0-13: both parents stay locked when one call drops partitions of both). A long-running query on the parent would block it and queue later inserts behind it. Mitigations:

- `p_lock_timeout` (default 2 s, `tcs.retention.drop-lock-timeout`): the drop gives up and the next run (1 min later) tries again. The timeout is set with `set_config(…, true)`, so it stays in force until the end of the calling transaction; the maintainer runs the drop in a transaction of its own (03 §3.10).
- An open insert transaction also blocks the drop (`ROW EXCLUSIVE` conflicts with `ACCESS EXCLUSIVE`); ingester batches are short, so the drop normally gets the lock within the timeout.
- Query statements are bounded by `statement_timeout` (5 s).
- `DETACH PARTITION … CONCURRENTLY` would avoid the parent lock but cannot run inside a function or transaction block; it is the fallback if lock waits show up in the benchmark, at the cost of running maintenance as the owner role outside a transaction.

**Deviation (Phase 4 metrics).** The SQL drop function returns one grand total, but `tcs.partitions.dropped` is tagged by table. `PartitionRepository.countEndingBefore(bound)` therefore counts candidates per parent in the same advisory-locked transaction immediately before `dropEndingBefore`; the maintainer increments each tagged counter only after that transaction commits. The live `tcs.partitions.ahead` gauge uses `coveredUntil()` and clamps exhausted/missing/error coverage to zero.

### 7.6 pg_partman as an alternative

`pg_partman` 5.x could create and drop the partitions with `partition_by` time and `retention`. Not chosen: the partition functions above are simpler to test with Testcontainers, need no extension, and keep the width and window in the application's configuration.

---

## 8. Read path

All reads run on the replica (02 ADR-09) with `SET LOCAL statement_timeout`.

### 8.1 Trace by id

```sql
SELECT received_at, start_time, span_id, duration_ns, parent_span_id, resource_hash, flags, kind, status_code,
       service_name, name, scope_name, scope_version, status_message, trace_state, dropped_counts,
       scope_attributes, attributes, events, links
FROM tc.span
WHERE trace_id = :trace_id
ORDER BY start_time, (span_id < 0), span_id
LIMIT :max_spans_plus_one;

SELECT resource_hash, schema_url, attributes FROM tc.resource WHERE resource_hash = ANY(:hashes);
```

Plan: `Append` of one `Index Scan using span_p…_trace_id_span_id_received_at_key` per partition (≤ 8), each returning only this trace's rows.

### 8.2 Span by id

```sql
SELECT trace_id, name, service_name, start_time
FROM tc.span
WHERE span_id = :span_id
ORDER BY start_time DESC
LIMIT :max_matches;
```

### 8.3 Attribute search

```sql
WITH criteria(key, value) AS (
    SELECT * FROM unnest(:keys::text[], :values::text[])
), matches AS (
    SELECT a.trace_id
    FROM tc.trace_attribute a
    JOIN criteria c ON c.key = a.key AND c.value = a.value
    WHERE a.received_at >= :received_from          -- :from − clock skew allowance; prunes partitions
      AND a.start_time  >= :from
      AND a.start_time  <  :to
    GROUP BY a.trace_id
    HAVING count(DISTINCT (a.key, a.value)) = :criteria_count
)
SELECT trace_id
FROM matches
WHERE trace_id < :cursor_trace_id   -- omitted on the first page
ORDER BY trace_id DESC
LIMIT :limit_plus_one;
```

- `received_at ≥ start_time` holds for every span (a span is exported after it ends), up to clock skew between the producer and the broker; hence `received_from = from − tcs.query.clock-skew-allowance`.
- Each criterion is an index range scan on `trace_attribute_uk` (`key`, `value` prefix) per partition; `start_time` comes from the `INCLUDE` column.

**Deviation (Phase 3 review).** Pages are ordered by `trace_id DESC` alone, and the cursor is the last trace id (base64url of its 32 hex characters). The earlier `(matched_at, trace_id)` key was mutable: a late span lowers a trace's earliest matching start, moving it across the cursor, so pages duplicated or lost traces. The id order is immutable; `min(start_time)` is gone from the query because nothing consumes it any more.

### 8.4 Summaries of a page of traces

```sql
SELECT trace_id,
       count(*)                                                        AS span_count,
       count(*) FILTER (WHERE status_code = 2)                          AS error_count,
       min(start_time)                                                  AS start_time,
       max(start_time + make_interval(secs => duration_ns / 1e9))       AS end_time,
       array_agg(DISTINCT service_name ORDER BY service_name)           AS service_names,
       bool_or(parent_span_id IS NULL)                                  AS root_span_found,
       (array_agg(service_name ORDER BY parent_span_id IS NOT NULL, start_time, (span_id < 0), span_id))[1] AS root_service_name,
       (array_agg(name         ORDER BY parent_span_id IS NOT NULL, start_time, (span_id < 0), span_id))[1] AS root_span_name
FROM tc.span
WHERE trace_id = ANY(:trace_ids)
GROUP BY trace_id;
```

`parent_span_id IS NOT NULL` sorts `false` first, so the earliest parentless span is the root; for a partial trace the earliest span is used.

**Deviation (Phase 2).** Ties on `start_time` fall back to the span id in **unsigned** order — `(span_id < 0), span_id` expresses it for the signed `bigint` — the same order as `SpanId.compareTo` in the domain (05 §4.1), so SQL and domain summaries agree. The trace-by-id query (§8.1) orders the same way.

### 8.5 Searchable keys seen in the window (skip scan)

```sql
WITH RECURSIVE seen(key) AS (
    (SELECT key FROM tc.trace_attribute ORDER BY key LIMIT 1)
    UNION ALL
    SELECT (SELECT a.key FROM tc.trace_attribute a WHERE a.key > s.key ORDER BY a.key LIMIT 1)
    FROM seen s
    WHERE s.key IS NOT NULL
)
SELECT key FROM seen WHERE key IS NOT NULL;
```

Each step is a `Merge Append` of ≤ 8 index probes; with a few dozen keys the query takes milliseconds.

### 8.6 Business operation walk

Query 1 — traces carrying any of the frontier values:

```sql
SELECT DISTINCT a.trace_id
FROM tc.trace_attribute a
JOIN unnest(:keys::text[], :values::text[]) AS v(key, value) ON v.key = a.key AND v.value = a.value
LIMIT :limit;
```

Query 2 — the definition's key values on the new traces:

```sql
SELECT trace_id, span_id, key, value, start_time
FROM tc.trace_attribute
WHERE trace_id = ANY(:trace_ids)
  AND key = ANY(:definition_keys);
```

Query 2 is an index-only-style scan of `trace_attribute_trace_idx` (`trace_id, key` + included columns). The IdP example runs 3 rounds = 5 queries plus one summary query.

---

## 9. Capacity planning

All values are **assumptions** for the benchmark (§10).

### 9.1 Inputs

| Input | Value | Source |
|---|---|---|
| Spans/s | 20 000 avg, 60 000 peak | 02 §2.4, profile M |
| Spans per trace | 20 | A1 |
| Searchable values per trace | 5 | A4 |
| Window on disk | 70 min (60 min + one partition) | §7.2 |
| Span attributes | ≈ 10 per span, ≈ 450 B as jsonb | measure |

### 9.2 Bytes per row

**`span`**

| Part | Bytes |
|---|---|
| Tuple header + null bitmap | 28 |
| Fixed columns (`received_at`, `start_time`, `span_id`, `duration_ns`, `parent_span_id`, `resource_hash` = 48; `trace_id` 16; `flags` 4; `kind`, `status_code` 4) | 72 |
| `service_name`, `name`, `scope_name`, `scope_version` (≈ 20 + 25 + 35 + 8 + headers) | 92 |
| `attributes` jsonb (10 keys) | 460 |
| `events`, `links`, `status_message`, others (average; mostly NULL) | 50 |
| Line pointer | 4 |
| **Heap** (with ≈ 5 % page-fill loss) | **≈ 740** |
| `span_uk` (`uuid`, `bigint`, `timestamptz` = 32 + 8 tuple header + 4 line pointer, ≈ 70 % fill from random trace ids) | ≈ 63 |
| `span_span_id_idx` (8 + 8 + 4, ≈ 70 % fill) | ≈ 29 |
| **Total per span** | **≈ 830** |

**`trace_attribute`**

| Part | Bytes |
|---|---|
| Heap row (header 28, `received_at`, `start_time`, `span_id` 24, `trace_id` 16, key ≈ 16, value ≈ 21, line pointer 4) | ≈ 110 |
| `trace_attribute_uk` incl. `start_time` (≈ 85 B entry, 70 % fill) | ≈ 120 |
| `trace_attribute_trace_idx` incl. included columns (≈ 65 B entry, ≈ 90 % fill: trace ids arrive grouped) | ≈ 35 |
| **Total per row** | **≈ 265** |

### 9.3 Disk

| Item | Average hour | Peak hour |
|---|---|---|
| Spans on disk (70 min) | 84 M | 252 M |
| `span` | 70 GB | 209 GB |
| `trace_attribute` rows | 21 M | 63 M |
| `trace_attribute` | 5.6 GB | 17 GB |
| `resource`, `data_partition` | < 0.1 GB | < 0.1 GB |
| **Data** | **≈ 76 GB** | **≈ 226 GB** |
| `pg_wal` (`max_wal_size` 32 GB + headroom for lag of the replica / archiver) | 64 GB | 64 GB |
| Temp, autovacuum of catalogs, slack | 50 GB | 50 GB |
| **Total** | ≈ 190 GB | ≈ 340 GB |

**Recommendation: 1 TB NVMe per node** for profile M. It covers the peak with ≈ 3× headroom, a 2× longer window if the business asks for it, and the attribute-heavy services that will exceed the assumptions.

| Profile | Peak data | Recommended disk |
|---|---|---|
| S | ≈ 23 GB | 200 GB |
| M | ≈ 226 GB | 1 TB |
| L | ≈ 1.13 TB | 3 TB, and confirm the write rate (§10) |

### 9.4 Write throughput and WAL

- WAL per span ≈ row (740) + 2 index entries (≈ 100) + record overhead (≈ 60) ≈ 0.9 KB, × 1.5 for full-page images after checkpoints ≈ 1.35 KB.
- Profile M: ≈ 27 MB/s average, ≈ 80 MB/s peak, ≈ 2.3 TB/day of WAL. WAL is not archived (§13), so this is a disk-bandwidth and replication-bandwidth figure, not a storage one.
- Heap + index writes ≈ 70 MB/s at peak; NVMe handles this easily. The real limit is CPU per row for parsing arrays and index maintenance (§9.6).

### 9.5 Memory

- The working set is the newest one or two partitions for writes (≈ 2 × 20 GB at peak) plus the index pages of the whole window for reads (≈ 30 GB at peak).
- `shared_buffers` = 16 GB, OS page cache ≈ 40 GB on a 64 GB node: the indexes of the window and the hot heap stay in memory.
- `work_mem` = 32 MB (grouping in §8.3 and §8.4), `maintenance_work_mem` = 1 GB.

### 9.6 CPU (assumption, to be measured)

- Bulk `INSERT … unnest` with two indexes per table: assume ≈ 15 µs of CPU per span row and ≈ 6 µs per attribute row on a modern core. At 60 000 spans/s + 15 000 attribute rows/s this is ≈ 1 core of backend time plus WAL writing, checksums and replication sender.
- Reads: small.
- Recommendation: 16 vCPU per node, which leaves headroom for 24 concurrent ingest connections at peak and the query load.

### 9.7 Connections

| Client | Pool per pod | Pods | Total |
|---|---|---|---|
| `tc-ingester` | `concurrency` (8) + 2 | 3 | 30 |
| `tc-query-api` | 10 | 2 | 20 (on the replica) |
| `tc-schema-migrator` | 2 | 1 | 2 |

`max_connections = 200`. No PgBouncer is needed at this size.

### 9.8 Kafka topic

- Wire bytes per trace ≈ 20 × 450 B + 3.5 records × (700 B resource + ≈ 100 B framing and headers) ≈ 11.8 KB.
- Profile M: 1 000 traces/s × 11.8 KB ≈ 11.8 MB/s ≈ 1.0 TB/day uncompressed; zstd ≈ 4× (A3) → ≈ 255 GB/day; × RF 3 ≈ 765 GB/day across the cluster.
- With 6 h retention: ≈ 190 GB across the cluster.

---

## 10. Benchmark plan

| # | Question | Method | Pass |
|---|---|---|---|
| B1 | Bytes per span and per attribute row | Ingest 10 M spans of the demo IdP traffic; `pg_total_relation_size` per partition | Within ± 30 % of §9.2, else re-size |
| B2 | Sustained ingest rate of one primary | Replay a recorded topic at increasing rates with 24 consumers | ≥ 60 000 spans/s for 2 h, batch p95 < 2 s, lag stable |
| B3 | `unnest` vs `COPY` into a temp table | Same data, both writers | Switch to `COPY` only if > 25 % faster at peak |
| B4 | Drop under load | Drops every 10 min during B2 with interactive queries | No lock wait > 2 s on inserts; no failed drop twice in a row |
| B5 | Query latency | Trace by id, span by id, search with 1 and 2 criteria, IdP walk, during B2 | NFR-05 |
| B6 | Autovacuum off | Compare index-only scan heap fetches and query p95 with and without a per-partition `VACUUM` after close | Decide §7.4 |
| B7 | Failover data loss | Kill the primary during B2; compare Kafka offsets with rows | Lost window ≤ replication lag |

---

## 11. PostgreSQL configuration (profile M, primary and replica)

```ini
# memory
shared_buffers = 16GB
effective_cache_size = 44GB
work_mem = 32MB
maintenance_work_mem = 1GB

# WAL and checkpoints
wal_level = replica
wal_compression = zstd
max_wal_size = 32GB
min_wal_size = 4GB
checkpoint_timeout = 15min
checkpoint_completion_target = 0.9
synchronous_commit = on
archive_mode = off                 # no PITR for one-hour data (§13)

# parallelism and I/O
max_worker_processes = 16
max_parallel_workers = 8
max_parallel_workers_per_gather = 2
io_method = worker                 # PostgreSQL 18 asynchronous I/O
effective_io_concurrency = 200
random_page_cost = 1.1

# connections and timeouts
max_connections = 200
idle_in_transaction_session_timeout = 60s

# replication
max_wal_senders = 5
hot_standby = on
hot_standby_feedback = off         # replica queries must not hold back cleanup; they are short anyway
max_standby_streaming_delay = 10s

# autovacuum (data partitions disable it per table)
autovacuum_naptime = 30s
```

---

## 12. Roles and grants

| Role | Login | Member of | Purpose |
|---|---|---|---|
| `tc_owner` | no | — | Owns schema `tc`, tables and functions |
| `tc_migrator` | yes | `tc_owner` | Runs Liquibase |
| `tc_ingester` | yes | — | Inserts data, executes the partition functions |
| `tc_query` | yes | — | Reads |

Grants are in §4.3. Roles and passwords are created by infrastructure code (as in v1; the test bootstrap `iac-bootstrap.sql` in `tc-test-infra` no longer creates the v1 roles `tc_maintenance`, `tc_enricher`, `tc_admin`).

---

## 13. High availability and backup

- **Topology:** Patroni with one primary and one asynchronous streaming replica in another availability zone. The query API reads from the replica.
- **Failover:** automatic (Patroni). The ingester reconnects through the Patroni-managed service; uncommitted batches are retried from Kafka.
- **Data loss on failover:** transactions not yet streamed are lost although their offsets are committed (02 §11.1). Bound: replication lag, alerted at 10 s. Switch to `synchronous_commit = remote_write` with a synchronous standby if this is not acceptable (≈ 1 ms extra per batch commit).
- **Backup:** none for data. A backup of one-hour diagnostic data would be older than the data it restores by the time it is used. Recovery of a lost cluster = run the migrator on a new cluster and reset the consumer group to `now − window` (`kafka-consumer-groups --reset-offsets --to-datetime`), which reloads the last hour from Kafka.
- **Schema:** lives in the changelog; the migrator recreates it.
