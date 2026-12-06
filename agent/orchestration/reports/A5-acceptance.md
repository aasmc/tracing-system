# A5 acceptance — ACCEPT

Base: `357972c`. Acceptor: agent-47 (`work-acceptance-reviewer`).

**ACCEPT.** All A5/stage-5 requirements, three original HIGH findings, the multi-span initial-requeue defect and acceptance blocker A5-REBUILD-01 are closed.

## Evidence

- Persistent bounded `operation_work_request` queue uses `request_version`/`processed_version` CAS instead of a commit-unsafe received-at high-water mark. Ordinary ingest publishes every trace in the same transaction; important copy republishes after classification. Late spans without definition keys are included.
- Processing covers all definitions before acknowledgement; concurrent upsert leaves fresh work pending. Controlled tests cover late commit order, late ERROR, rollback/CAS and important cleanup recovery.
- Initial and fingerprint rebuild share `requeueLiveTraces(now)`: DISTINCT-equivalent UNION of ordinary span IDs and unexpired important trace IDs. It prevents multi-span cardinality violations and rebuilds important-only operations even after ordinary and completed-queue cleanup.
- Deterministic smallest-UUID merge, replay, late error latch, multiple primary values, truncation, per-definition locking, post-commit metrics, partial reads and important expiry are covered by real PostgreSQL tests.
- Existing operation APIs read projection without `OperationLinker`; additive `partial`/`dataAsOf` and canonical OpenAPI are green.
- Final full combined `mvn -pl tc-ingester,tc-query-api -am verify`: **BUILD SUCCESS**, query-api 111 IT, projector 8 IT, persistence 53 IT + 2 architecture, ingester 80 tests; zero failures/errors/skips and all coverage gates passed.
- Final independent review `A5-review.md`: **APPROVE**.

No blocker remains.
