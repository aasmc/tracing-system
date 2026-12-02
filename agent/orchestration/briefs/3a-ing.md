# Brief 3a-ing — Phase 3 step a: ingester application API (plan item 3a-1)

## Goal

The module `tcs-v2/tc-ingester` gains its application-layer API: the types of plan item 3a-1 with full Russian Javadoc contracts, compiling under `-Werror`. Implementations are stubs throwing `UnsupportedOperationException` where a type needs a body (plan §0.1 step-a convention). No Kafka listener, no scheduler — those are Phase 4.

## Scope

- Module: `tcs-v2/tc-ingester`, package `ru.aasmc.tracing.collector.ingester` (sub-packages as the design dictates).
- Types: `OtlpRecordDecoder`, `IngestBatchBuilder` (application-level: decoded OTLP → `IngestBatch` of tc-persistence; note the name clash with the persistence test-model builder — same name is the plan's choice, different package), `ResourceWriteCache`, `IngestService`, `DeadLetterPublisher` (interface), `IngesterProperties` (`@ConfigurationProperties`).
- Out of scope: Kafka configuration/listener (Phase 4), implementations beyond stubs, tests (step c).

## Contracts

Read before writing:

- `agent/design-v2/03-low-level-design.md` §3 — the ingester sections: record flow, decode errors, searchable-key selection (header ∪ configured), value/per-span caps, resource hashing and the write cache semantics, DLQ behaviour, expired/future record handling, properties.
- `agent/design-v2/06-use-cases.md` — the ingest use cases (UC-01… as applicable).
- The persistence ports you already know (`SpanBatchWriter`, `PartitionRepository`, `IngestBatch`, row records) — you built them.
- Domain types from tc-domain (`Span`, `Attributes`, `IndexedValues`, `RetentionWindow`, `ResourceHash`).

Key semantics the Javadoc must pin down (from 03 §3): what happens with an unparsable record (DLQ with reason headers), with a record older than the retention window (skip + count), with a future record beyond tolerance (DLQ), when the DLQ is unavailable (the whole batch fails, nothing written), cache entry recorded only after commit.

## Rules

- `agent/orchestration/CONVENTIONS.md` and `CLAUDE.md` are binding: Russian Javadoc, self-contained, no design/plan citations, `NamedParameterJdbcTemplate` if any JDBC appears (it should not here), `-Werror`, Spotless.
- Verify with: `cd tcs-v2 && mvn verify -pl tc-ingester -am` (BUILD SUCCESS, no new tests).

## Report

Write `agent/orchestration/reports/3a-ing.md` per the template, return it verbatim. Flag every signature decision the docs did not pin down. Cap: ~40 lines.
