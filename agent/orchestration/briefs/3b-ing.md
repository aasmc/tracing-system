# Brief 3b-ing — Phase 3 step b: ingester test model (plan items 3b-1, 3b-2)

## Goal

The test model the red ingester tests (A-01…A-07) will be written against exists and compiles: golden OTLP records built by the starter's real encoder, and an invalid-record factory. No tests yet.

## Scope

- Test-jar of `tcs-v2/tc-ingester`, package `ru.aasmc.tracing.collector.testmodel.ingest` (mirror the test-jar setup of tc-persistence/tc-domain).
- **3b-1 `OtlpRecords`**: builds Kafka records (`ConsumerRecord<String, byte[]>`) from the starter's real `OtlpTraceRequestEncoder` output, with the `tcs-searchable-attribute` headers and record timestamps. Depends on the starter module (`otlp-kafka-export-tracing-starter`, test scope) — check what it publishes; if the encoder is not on its main artifact's API, report instead of working around.
- **Golden files**: one golden record per IdP service (T1/T2/T3 of the IdP scenario), stored under `src/test/resources` (or the test-jar's resources), with a regeneration mechanism and a **diff check that fails the build when the starter's encoding changes** (a test or a verify-phase check comparing freshly encoded bytes with the golden file). Plan T13: the starter tests stay broker-free; this golden mechanism is the Phase-3 side of the wire contract.
- **3b-2 `InvalidRecords`** factory: garbage bytes, v1 JSON record, 15-byte trace id, zero span id, `end < start` — each producing a `ConsumerRecord` the decoder must reject with a specific `RejectionReason`.
- Out of scope: test classes (`*IT`), production implementations, changes to the starter itself (if the starter's API is insufficient — report).

## Contracts

- `agent/design-v2/09-implementation-plan.md` §5.2 — the exact capabilities.
- Your 3a-ing API (`DecodedRecord`, `RejectionReason`, `IngestBatchBuilder.StampedRecord`) — the fixtures must feed it.
- The starter's encoder and header contract: `tcs-v2/otlp-kafka-export-tracing-starter` main sources + its README (the wire contract).
- `IdpScenario` from the tc-domain test-jar for the golden scenario values.
- Kafka record shape: key = 32 lowercase hex trace id, value = OTLP protobuf bytes, headers per the starter README. Testcontainers Kafka is NOT needed here (T13) — records are built in memory.

## Rules

- `CONVENTIONS.md` + `CLAUDE.md` binding (Russian Javadoc, self-contained).
- `mvn spotless:apply`; verify: `cd tcs-v2 && mvn verify -pl tc-ingester -am` — BUILD SUCCESS, zero new tests (the golden-diff check may be a `*Test` if it fits surefire rules, otherwise wire it as part of step c and say so).

## Report

Write `agent/orchestration/reports/3b-ing.md` per the template, return verbatim. Cap: ~40 lines.
