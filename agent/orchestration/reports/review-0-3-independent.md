# Independent review of committed Phases 0–3 (agent-14, 2026-12-02)

**Status:** CHANGES REQUIRED. Read-only review; no files changed and no full build run by the reviewer. The baseline `mvn verify` run by the orchestrator was green.

## Findings

### 1. MEDIUM — sub-millisecond positive timeouts silently become zero

Locations: `QueryTransactions.java:45-48`, `JdbcPartitionRepository.java:64-69,91-92`, `002-partition-functions.sql:73`.

`tcs.query.statement-timeout=500us` and `tcs.retention.drop-lock-timeout=500us` pass `Duration > 0` validation, but `toMillis()` returns zero. PostgreSQL interprets zero `statement_timeout`/`lock_timeout` as disabled. Reject DB timeouts below 1 ms at configuration startup and add regression tests.

### 2. MEDIUM — microsecond partition widths are inconsistent across Java, JDBC and DDL

Locations: `RetentionWindow.java:57-60`, `JdbcPartitionRepository.java:91-92`, `SchemaMigratorApplication.java:42-44`, `002-partition-functions.sql:43-49`.

- At `500ms`, partition names omit fractional seconds, so two partitions receive the same name and creation fails.
- At `1500us`, `toMillis()` changes the width to 1 ms and Java/PostgreSQL grids diverge.
- At `1us`, the JDBC interval becomes zero and is rejected.

Pass seconds as `getSeconds()` plus the fractional nanosecond part, include microseconds in partition names, and test `500ms` and `1500us`, including migrator startup.

### 3. MEDIUM — the keyset cursor duplicates a trace after a later-arriving earlier span

Locations: `JdbcAttributeSearchRepository.java:47-81`, `AttributeSearchImpl.java:110-136`.

With page size one, page one returns A at 10:00. If A then receives a matching span at 09:30, its recomputed `min(start_time)` moves behind the cursor `(10:00, A)`, so A appears again on page two ahead of B. The existing paging test uses immutable rows only. Use an immutable order or a materialized snapshot and add this regression case; adding more cursor parameters alone is insufficient.

Orchestrator decision: use immutable `trace_id DESC` ordering and a cursor containing only `trace_id`; update the application/storage/use-case/sequence contracts accordingly.

### 4. MEDIUM — a throwing `toString()` escapes the tracing interceptor

Location: `TraceAttributeInterceptor.java:96-136`.

SpEL evaluation is protected, but `value.toString()` in `setTyped()` is outside the catch. A tracing value can therefore break an otherwise successful business method and prevent later attributes. Cover conversion and searchable-key registration by the same handling, log, continue, and test a result whose `toString()` throws.

### 5. LOW — bytes collide with a valid kvlist containing `$bytes`

Locations: `OtlpJson.java:89-99`, `AttributeViews.java:53-94`.

A kvlist `{"$bytes":"AQID"}` has the same JSON form as actual bytes and is read with the wrong type, including in nested arrays/maps. Use an unambiguous tagged encoding/escape and add a nested round-trip test.

Orchestrator decision: encode every nested kvlist as `{"$kvlist":{...}}`; keep the bytes tag `{"$bytes":"..."}`. Decode both tags recursively. Top-level attribute maps stay unchanged.

### 6. LOW — maximum integer limits overflow `limit + 1`

Locations: `QueryProperties.java:33-46`, `TraceAssemblerImpl.java:58-67`, `AttributeSearchImpl.java:107-123`.

`max-spans-per-trace` or `max-page-size` equal to `Integer.MAX_VALUE` pass validation but produce a negative SQL limit. Require both maxima to be `< Integer.MAX_VALUE`, as `WalkLimits.maxTraces` already does, and add property tests.

## Areas checked without additional findings

- Idempotent resource/span/attribute writes, monotonic `last_seen_at`, transaction rollback and in-batch deduplication.
- Resource cache after-commit/rollback and monotonic concurrent merge behaviour.
- Retention boundaries on ordinary settings, advisory locks, create+attach, gap filling, separate maintenance transactions and security-definer functions.
- OTLP null/poison/id/time/link handling and unsigned dropped counts.
- UUID/unsigned span-id SQL ordering, named parameters, nullable `queryForObject` handling in production adapters, recursive key scan and ordinary timeout mapping.
- Business-operation cycle/limit/round handling and deterministic correlation order.
- Starter OTLP grouping, searchable headers, Kafka partial failures and basic lifecycle.

## Additional orchestrator findings (not from agent-14)

- `Optional` record component/field, raw JDBC/positional placeholders in test infrastructure/tests, field/setter injection and `@Value` remained despite conventions.
- Some multi-line SQL used concatenation; several comments/Javadocs remained English.
- Aggregated Kafka batch WARN dropped the stack trace; `IngestService` did not defensively copy configured keys.
- `CLAUDE.md` had stale phase status; the knowledge base described future Kafka/HTTP adapters as existing.
- Review/acceptance verdicts were not persisted as separate orchestration artifacts; the pipeline now requires them.
