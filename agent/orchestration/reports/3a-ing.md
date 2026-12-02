# Report 3a-ing — ingester application API (plan 3a-1)

**Status:** DONE

## What exists now

All in `tcs-v2/tc-ingester`, package `ru.aasmc.tracing.collector.ingest` (sub-packages `decode`, `write`, `kafka`); Russian self-contained Javadoc; bodies that need logic throw `UnsupportedOperationException`.

- `decode/RejectionReason` — UNDECODABLE, INVALID_ID, INVALID_TIME, FUTURE_TIMESTAMP.
- `decode/DecodedRecord` — sealed: `Accepted(List<DecodedResourceSpans>)` / `Rejected(reason, detail)`; whole-record rejection pinned in Javadoc.
- `decode/DecodedResourceSpans` (domain `Resource` + raw protobuf bytes for hashing, content equals) and `decode/DecodedScopeSpans` (`InstrumentationScope` + validated `Span`s).
- `decode/OtlpRecordDecoder` — `decode(byte[]) → DecodedRecord`; validation rules (id lengths/non-zero, end ≥ start, empty request valid, record key ignored, unknown enum codes tolerated) pinned in Javadoc; body stub.
- `write/IngestBatchBuilder` — `build(List<StampedRecord>) → IngestBatch`; nested `StampedRecord(Accepted, receivedAt, SearchableKeys)`; hashing via `ResourceHash.of` over raw bytes, `service.name`/`unknown_service`, µs truncation, searchable-key indexing with length/per-span caps, in-batch dedup — all pinned; body stub.
- `write/ResourceWriteCache` — `isStale(hash, newestReceivedAt)` / `markWritten(map)`; record-time comparison, after-commit-only recording pinned; bodies stub.
- `kafka/DeadLetterPublisher` (interface) — header contract, synchronous send, DLQ outage fails the batch, duplicates tolerated.
- `IngestService` — `@Transactional ingest(List<ConsumerRecord<String, byte[]>>) → IngestResult`; expired → skip+count, future → DLQ, searchable keys = headers ∪ configured, cache filtered by commit-time registration; body stub.
- `IngestResult` record + `of(int, IngestBatch)`.
- `IngesterProperties` — `@ConfigurationProperties("tcs")` with nested `Ingest`/`Indexing`/`Retention` records, validation, `retentionWindow()` building the domain `RetentionWindow`; registered via `@ConfigurationPropertiesScan`; defaults added to `application.yaml`.

## Verification

- Command: `cd tcs-v2 && mvn verify -pl tc-ingester -am`
- Result: BUILD SUCCESS; `-Werror` clean, Spotless applied, `IngesterApplicationIT` green (context binds the new properties), no new tests.

## Deviations from the brief / design

- Package is `ru.aasmc.tracing.collector.ingest` (existing module package, matches 03 §3.3), not `…ingester` as the brief literally said.

## Follow-ups for the orchestrator

Signature decisions the docs did not pin down:

- `DecodedRecord.Accepted` carries only decoded content; `receivedAt`/`SearchableKeys` are attached by the service via the builder's `StampedRecord` wrapper instead of the sketch's `withReceivedAt/withSearchableKeys` decorators (immutability, no half-stamped states).
- `DecodedResourceSpans` keeps the raw resource bytes (hash input) beside the domain `Resource` — the design says the hash is computed in the builder but does not say where the bytes travel.
- `IngestResult` shape: `(records, spans, attributeRows)`; the sketch's `of(records, batch)` is kept as factory.
- `IngesterProperties` is one `@ConfigurationProperties("tcs")` tree with three nested records (design shows three prefixes; one root keeps a single properties type as the plan names it). `RetentionWindow` is built by `retentionWindow()` because its `futureTolerance` comes from `tcs.ingest`.
- `IngestService` constructor takes `Collection<String> configuredSearchableKeys` (from `tcs.indexing.additional-keys`) rather than the properties object — narrow-signature convention.
- Bean wiring (decoder/builder/cache/service/DLQ publisher as beans, Kafka listener, maintainer) intentionally absent — Phase 4.
