# Report 3c-ing — red tests A-01…A-07 (ingester)

**Status:** DONE

## What exists now

- **API addition (flagged):** `partition/PartitionMaintainer` main stub — `boolean runOnce()` (true = this instance held the advisory lock and did the work), constructor `(PartitionRepository, RetentionWindow, dropLockTimeout, resourceRefreshInterval, Clock, PlatformTransactionManager)`; Javadoc pins per-step transactions/locks, cleanup only after a successful drop, 55P03 propagation. Scheduling/start-up wiring stays Phase 4.
- **API change (flagged):** `ResourceWriteCache.markWritten` replaced by `recordOnCommit(Map)` — registers a transaction synchronization, throws `IllegalStateException` outside a transaction; makes the after-commit contract testable at the cache (A-06).
- Test wiring: `@IngesterIT` now opts out of the superuser service connection and imports `IngesterTestConfiguration` — role-switching datasource (`TestRoles`/`RoleSwitchingDataSource` from tc-test-infra), persistence adapters as beans, the 3a-ing services built from their (stub-bodied) classes, `RecordingDeadLetterPublisher` fixture bean. This config is the step-d/Phase-4 wiring precursor.
- Test model additions: `RecordingDeadLetterPublisher` (records publications, `failWith`, `reset`); `OtlpRecords.singleSpan(...)` (unique-trace records via the real exporter), `OtlpRecords.emptyRequest(...)`.
- Red tests (all `@IngesterIT`, `given_when_then`, constructor injection, unique trace ids per test, fixed golden ids idempotent):
  - `OtlpRecordDecoderIT` (A-01, 3 tests) — golden records decode with every field; each `InvalidRecords` entry rejected with its reason; empty request accepted.
  - `IngestBatchBuilderIT` (A-02, 5 tests) — header ∪ configured keys only; length/per-span caps (local builder instances with small limits); resource hash over raw bytes + `service.name`/`unknown_service`; replay dedup + newest `seenAt`; µs truncation vs exact ns duration.
  - `IngestServiceIT` (A-03…A-05, 5 tests) — golden batch → rows via `JdbcProbe`; expired skipped (fresh control stored); future → DLQ; poison → DLQ with the rest written; DLQ down → batch fails, nothing written. Clock frozen at 09:20 via `MutableClock`.
  - `ResourceWriteCacheIT` (A-06, 3 tests) — record-time refresh decision, rollback leaves no entry, outside-transaction guard.
  - `PartitionMaintainerIT` (A-07, 3 tests) — clock-driven ensure/drop/resource-cleanup in its own 2041 months; external lock holder → run skipped (`false`); parent locked → `DataAccessException`, expired partitions stay.

## Verification

- Command: `cd tcs-v2 && mvn verify -pl tc-ingester -am` — **BUILD FAILURE** as expected: 20 tests, 16 errors + 3 failures; `IngesterApplicationIT` stays green; lower modules green.

## Failing tests (all red for the right reason)

- A-01 `OtlpRecordDecoderIT` — 3 × stub `UnsupportedOperationException` (decoder).
- A-02 `IngestBatchBuilderIT` — 5 × stub UOE (builder).
- A-03/A-04 `IngestServiceIT` — 4 × stub UOE (service).
- A-05 `IngestServiceIT` — assertion failure: expected `IllegalStateException`, got stub UOE = missing implementation.
- A-06 `ResourceWriteCacheIT` — 2 × stub UOE; guard test fails expecting `IllegalStateException`, got UOE.
- A-07 `PartitionMaintainerIT` — 2 × stub UOE; lock-timeout test fails expecting `DataAccessException`, got UOE.

## Deviations from the brief / design

- A-07's "exactly one of two concurrent runs works" is tested deterministically as: an externally held advisory lock makes `runOnce()` return `false` and change nothing (the holder-works case is the first test). A racy two-thread assert was avoided.
- A-04 asserts the DLQ *publication* (record, reason) via the fixture; the header names are the Phase-4 Kafka publisher's contract and are asserted there.
- The expired-record metric (`outcome=expired`) is Phase-4 metrics; A-03 asserts skip + result counts only.

## Follow-ups for the orchestrator

- Step d must implement the four stub bodies; `IngesterTestConfiguration` then stays as the wiring until Phase 4 moves bean definitions to main config (marked in its Javadoc).
- The golden ids (T1–T3) are shared by A-03/A-04 and idempotent; new step-d tests should keep using unique ids for new traces.
- tc-query-api untouched, as instructed.
