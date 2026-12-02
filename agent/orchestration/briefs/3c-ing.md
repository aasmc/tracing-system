# Brief 3c-ing — Phase 3 step c (ingester side): red tests A-01…A-07

## Goal

The ingester application tests A-01…A-07 exist, compile, and **fail for the right reason** (stub `UnsupportedOperationException`, never a compile error or an accidentally passing assertion).

## Scope

- Module: `tcs-v2/tc-ingester`, `*IT` classes, full-context via a new `@IngesterIT` meta-annotation (mirror `@PersistenceIT`; the JDBC adapters come from tc-persistence — component-scan them like `PersistenceAdaptersTestConfiguration` does, or reuse that configuration if it is exported; writes run as `tc_ingester` via `TestRoles`/`RoleSwitchingDataSource`, now in tc-test-infra).
- Tests (plan §5.3, behaviour column is the contract):
  - **A-01 `OtlpRecordDecoderIT`** — golden records (`IdpOtlpRecords`) decode with every field; each `InvalidRecords.all()` entry rejected with its expected `RejectionReason`; empty request accepted.
  - **A-02 `IngestBatchBuilderIT`** — only header ∪ configured keys indexed; value-length and per-span caps; resource hash and service name; in-batch dedup.
  - **A-03 `IngestServiceIT`** — a batch of IdP records becomes rows (verify via `JdbcProbe`); expired records skipped and counted; future records go to the DLQ.
  - **A-04 `IngestServiceIT`** — poison record lands in the DLQ with its headers, the rest is written.
  - **A-05 `IngestServiceIT`** — DLQ unavailable → the whole batch fails and nothing is written.
  - **A-06 `ResourceWriteCacheIT`** — refresh decided by record time; an entry is recorded only after commit (roll the transaction back → the resource is written again next time).
  - **A-07 `PartitionMaintainerIT`** — one run creates and drops partitions driven by the `MutableClock` (tc-test-infra); of two concurrent runs exactly one works (advisory lock); a lock timeout leaves state unchanged.
- `PartitionMaintainer` was not part of 3a-1: add its API now (per 03 §3.10: `runOnce()` semantics, lock, ensure+drop+cleanup in separate transactions, `tcs.retention.*` settings) as a stub, and flag the addition in the report.
- DLQ without a broker (Phase 4 owns real Kafka): register a recording `DeadLetterPublisher` test fixture bean (hand-written, T5 forbids `@MockitoBean`); for A-05 a fixture that throws. Per-class properties for limits/timeouts.
- Stubs for the 3a-ing services so the context starts; mark for deletion in step d.
- Out of scope: implementations (step d), Kafka listener/scheduler (Phase 4).

## Contracts

- `agent/design-v2/09-implementation-plan.md` §5.3; `agent/design-v2/03-low-level-design.md` §3 (decode/batch/cache/DLQ semantics, maintainer behaviour); your 3a-ing API and 3b-ing test model.
- T1–T13: unique data per test (T8 — the container is shared and reused), partitions only via `TestPartitions`/`PartitionMaintainer` (T10), `given_when_then`, plain `@DisplayName`.

## Rules

- `CONVENTIONS.md`, `CLAUDE.md` (Russian comments). `mvn spotless:apply`.
- Verify: `cd tcs-v2 && mvn verify -pl tc-ingester -am` — expected BUILD FAILURE from the red tests; per-class red reasons in the report.

## Report

Write `agent/orchestration/reports/3c-ing.md` per the template, return verbatim. Cap: ~50 lines.
