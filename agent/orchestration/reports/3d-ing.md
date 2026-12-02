# Report 3d-ing — ingester implementations, A-01…A-07 green

**Status:** DONE

## What exists now

- `decode/OtlpRecordDecoder` — real OTLP protobuf parsing (`opentelemetry-proto` promoted to main scope): full domain mapping (all `AnyValue` cases incl. `STRING_VALUE_STRINDEX` → `EmptyValue`, events, links, unsigned dropped counts), validation per the `RejectionReason` contract (id lengths/non-zero, parent 0/8 bytes, `end ≥ start`, negative times), whole-record rejection, invalid link contexts skipped and counted as dropped links.
- `write/IngestBatchBuilder` — resource hashing over raw bytes, `service.name`/`unknown_service`, µs truncation via `EpochNanos.toMicrosInstant()`, JSON columns via `OtlpJson`, searchable-key indexing with length cap and per-span row cap (attributes order), dedup: resources by hash with max `seenAt`, span rows by (trace, span, receivedAt) together with their attribute rows.
- `write/ResourceWriteCache` — `ConcurrentHashMap`, record-time staleness, `recordOnCommit` via `TransactionSynchronization.afterCommit` with monotonic merge; `IllegalStateException` outside a transaction.
- `IngestService` — the 03 §3.5 flow: expired → skip, future → DLQ, decode → DLQ on reject, searchable keys = `tcs-searchable-attribute` headers ∪ configured (header name is a local constant mirroring the starter's wire contract — the starter is a test-scope dependency), stale-resource filtering by the cache, write, after-commit cache recording; `@Transactional` kept, DLQ failure fails the batch before any write.
- `partition/PartitionMaintainer` — `runOnce()`: ensure → drop → (only if dropped > 0) resource cleanup + analyze, each step in its own transaction under `tryLock`; `false` when the ensure lock is held elsewhere; drop failures (55P03) propagate.
- **Refactor (DRY):** `OtlpJson` moved from the tc-persistence test model to tc-persistence **main** (`ru.aasmc.tracing.collector.persistence`) — it is the storage JSON encoding, now shared by the ingester; test-model and P-07 imports updated.
- `tc-ingester/pom.xml`: `opentelemetry-proto` main scope, `jacoco:check` gate (line 0.85 / branch 0.75).
- Docs: `03 §3.10` gained a **Deviation (Phase 3)** note (`runOnce()` shape, Phase-4 scheduling/metrics, `recordOnCommit`).

## Verification

- Command: `cd tcs-v2 && mvn verify -pl tc-ingester -am` — **BUILD SUCCESS**: tc-ingester 24 ITs + 2 golden tests green (A-01…A-07 plus coverage tests), all lower modules green, JaCoCo gate met.
- **JaCoCo tc-ingester: line 333/336 = 99.1 %, branch 116/130 = 89.2 %** (uncovered: `main()`, defensive id-length branches unreachable through the SDK-built fixtures).

## Deviations from the brief / design

- Two test alignments (assertions contradicted domain contracts, not the design): A-01 expected `schemaUrl == null`, domain `Resource` uses `""` for absent → `isEmpty()`; A-01's rich record made a span its own parent → distinct parent id. A-07's lock-timeout test now pre-covers the ahead range in `given` so the ensure step needs no parent lock and the cycle reaches the locked drop (assertions unchanged).
- New coverage tests added (rich raw-protobuf decode incl. every `AnyValue` case, decode-twice equality, full span-row encoding, cache merge directions, second maintainer run, `IngestResult`/`Indexing` validation) — strengthening only.

## Follow-ups for the orchestrator

- The `tcs-searchable-attribute` header name now lives in two main-code constants (starter's `KafkaSpanExporter` and `IngestService`); the golden/wire tests tie them together — a shared constants module would be over-engineering for one string.
- `STRING_VALUE_STRINDEX` (OTLP string interning) decodes to `EmptyValue`; if producers ever enable string tables, the decoder needs the string-table plumbing — noted in the code comment.
- Phase 4 still owns: Kafka listener/container config, real `DeadLetterPublisher`, `@Scheduled` + start-up run of the maintainer, metrics from `IngestResult`, and moving `IngesterTestConfiguration`'s bean wiring into main config.
