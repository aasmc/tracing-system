# Brief 3d-ing — Phase 3 step d (ingester side): implementations, A-01…A-07 green

## Goal

`OtlpRecordDecoder`, `IngestBatchBuilder`, `ResourceWriteCache`, `IngestService` and `PartitionMaintainer` are implemented; all 20 ingester tests pass; the stubs are gone.

## Scope

- Implement the stub bodies in `tcs-v2/tc-ingester` (`decode`, `write`, `partition` packages) against your red tests A-01…A-07 — they are the contract; do not weaken assertions. If a test contradicts 03 §3, report instead.
- Decoding uses the OTLP protobuf (`opentelemetry-proto`, already a dependency via the test model — promote to main scope as needed); validation per your `RejectionReason` contract; timestamps truncated to microseconds explicitly (spike 0-12: PgJDBC rounds).
- `IngestService` stays `@Transactional`; DLQ publication happens inside the batch flow per A-05 (DLQ failure fails the batch before any write commits).
- `ResourceWriteCache.recordOnCommit` — transaction synchronization per your 3c API change.
- `PartitionMaintainer.runOnce` — advisory lock via `PartitionRepository.tryLock` inside a transaction, ensure/drop/cleanup in separate transactions per its Javadoc (03 §3.10 semantics); scheduling is Phase 4, do not add it.
- **Metrics are Phase 4** — no MeterRegistry wiring now; counts live in `IngestResult`.
- **Coverage gate**: add the `jacoco:check` execution (line 0.85 / branch 0.75, verify phase) to `tc-ingester/pom.xml` as in tc-persistence/tc-query-api.
- **Docs**: any contract that differs from 03 §3 gets a "Deviation (Phase 3)" note in the doc + a line in the report. Note your two flagged API changes (`recordOnCommit`, `PartitionMaintainer` addition) — check whether 03 §3 shows the old shapes and update with deviation notes if so.

## Rules

- `CONVENTIONS.md`, `CLAUDE.md` (Russian, self-contained Javadoc). `mvn spotless:apply`.
- Verify: `cd tcs-v2 && mvn verify -pl tc-ingester -am` green incl. coverage gate. Another agent may run builds concurrently in tc-query-api; ignore transient failures there, never edit that module.

## Report

Write `agent/orchestration/reports/3d-ing.md` per the template, return verbatim. Include coverage numbers. Cap: ~50 lines.
