# Brief OS Phase 2 — codecs, ordinary Bulk writer and retention (MVP)

## Goal

Implement Tasks 2.1–2.3 of `agent/design-v2/11-opensearch-migration-plan.md` for the functional MVP. Move ordinary span/attribute/resource writes and ordinary retention to OpenSearch while preserving the existing ingest/Kafka/API contracts. One OpenSearch node, one primary shard and zero replicas per index. No load tests, sharding, HA drills, dual write or PostgreSQL data migration.

## Baseline and mandatory constraints

- Phase 0 `adf77a5`, Phase 1 `5ff33d2`; independent acceptance is green. Reuse the explicit client, Jackson 3, versioned templates, probe and scoped test fixtures.
- Follow the approved plan ADR-OS-02…04 and ADR-OS-08, `agent/orchestration/CONVENTIONS.md`, `CLAUDE.md`, TDD and full-context integration-test conventions.
- **Document all new production code** with self-contained Russian Javadoc and local comments for non-obvious algorithms. No FQDN in code; use imports.
- Small deterministic datasets only. Existing JDBC contract tests and the 526-test Phase 1 baseline must remain green. The stopped interactive demo must not be started until the MVP deployment phase.

## Task 2.1 — document codec

1. Implement `SpanDocument`, `AttributeDocument`, `ResourceDocument`, `OpenSearchDocumentMapper`, `DocumentIds` and focused mapper tests in the planned packages. Map every field of `SpanRow`, `AttributeRow`, `ResourceRow` without changing those ports/rows or public DTOs. Add `end_time`, `schema_version=1` and canonical `content_hash` as required by the templates.
2. Use fixed-width lowercase unsigned hex for trace/span/resource IDs and correct reverse conversion to domain `TraceId`, `SpanId`, `ResourceHash`. Include receivedAt epoch millis in ordinary natural IDs exactly as ADR-OS-03. Attribute IDs use SHA-256 of the documented natural key and must remain below OpenSearch's 512-byte ID limit.
3. Preserve arbitrary OTLP JSON types and source semantics, including int64 boundaries, doubles/special domain forms, kvlist and bytes. `start_time` is truncated to microseconds for API compatibility; computed `end_time` uses start nanos + duration for precise ordering. Deterministic serialization/hash excludes `_seq_no`, `_version`, PIT and write-time metadata.
4. Reuse the existing `EncodingsIT` cases/golden fixture where appropriate. Prove full row↔document round-trip, duplicate ID determinism, negative signed-long values, equal microsecond starts and JSON fidelity. No placeholders or unmapped fields.

## Task 2.2 — Bulk writer

1. Implement `OpenSearchBulkExecutor`, `OpenSearchSpanBatchWriter`, `BulkFailure` and `OpenSearchSpanBatchWriterIT`. Group operations by concrete receivedAt bucket while preserving resource→span→attribute ordering, routing, bounded action/byte splits and `wait_for_active_shards=1`. Do not use `refresh=true` on the ordinary path.
2. Implement the `SpanBatchWriter` port and explicitly replace only the ordinary writer import in ingester. Other ports can temporarily remain on their existing adapters until their own phases; do not write the same data to both backends.
3. Inspect HTTP status, top-level `errors`, every item error/status and every shard result. Deterministic `create` 409 is accepted only after realtime GET with the same routing and exact `content_hash`; identical payload is a duplicate, conflicting payload fails the batch. Index-not-found for an expired bucket must be classified as expired, not silently recreated.
4. Implement bounded exponential backoff+jitter for retriable failures and explicit non-retriable mapping/content errors. Metrics/logs contain counts/error categories only, never document payload/PII. Success is returned only after the complete ordinary writer, existing important processing and work request succeed; Kafka `AckMode.BATCH` remains offsets-after-return.
5. Remove the assumption that one JDBC `@Transactional` makes an OpenSearch batch atomic. Document replay recovery for ordinary→important→work ordering. Do not break existing JDBC repository contracts or claim cross-store atomicity.
6. Test small batches for replay, partial sub-bulk failure followed by complete replay, mapping 400, retriable 429/503/timeout, lost connection after acknowledge, conflicting 409 and offsets remaining uncommitted on failure. Use real OpenSearch failure modes where practical; no MockitoBean/SpyBean.

## Task 2.3 — index maintenance and retention

1. Implement `OpenSearchIndexRepository` and `OpenSearchIndexMaintainer` with the same `RetentionWindow` boundaries as the current `PartitionMaintainer`: ensure coverage ahead, reconcile read aliases, remove expired indices from aliases, then delete concrete span/attribute/resource buckets. Never delete important/permanent indices.
2. Provision only valid future/current buckets; never recreate an expired bucket during a late write. Maintenance and writer races must produce the existing expired/retry behavior. Add the existing coverage/dropped/provisioning metrics with OpenSearch-specific details where needed, without breaking Prometheus naming unnecessarily.
3. Coordinate destructive maintenance with a lease/CAS mechanism suitable for the existing single-node lease index. A lost fencing token must stop the destructive step. Repeating every step after partial failure must be safe. Full multi-scheduler/HA testing is not required for the MVP, but the correctness mechanism must not be a placeholder.
4. Replace only ordinary partition maintenance in ingester configuration; keep important maintenance for its phase. Update `SchedulerIT` and add focused repository/maintainer ITs for future coverage, exact drop boundary, permanent-index preservation, old write race, partial three-family deletion and repeated maintenance.
5. Verify shortened retention with a small functional dataset, not the previous heavy benchmark harness. Do not run load tests.

## Verification and report

- Work contract-first: focused red for correct reason, implementation, green. Reuse the existing `SpanBatchWriterIT`, ingest integration tests and `SchedulerIT` rather than weakening them.
- Run Spotless, `mvn verify -pl tc-ingester,tc-opensearch -am` and `git diff --check`. Check the exact client/Jackson dependency tree.
- Document all lifecycle/schema changes in code. Do not edit the plan, STATE, README/KB and do not commit.
- Write `agent/orchestration/reports/os-phase2.md`: DONE/BLOCKED, files, red/green evidence, exact test totals, replay/retention proof, deviations and remaining read/important/settings/operation work, under ~100 lines.

Return DONE/BLOCKED, changed files, verification and blockers.
