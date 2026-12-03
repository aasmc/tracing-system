# Brief 4-kb — refresh the knowledge base after Phase 4 acceptance

## Scope

Update only `docs/knowledge-base/index.html` after the Phase 4 ACCEPT verdict and final code corrections. Follow `.agents/skills/tcs-knowledge-base/SKILL.md`; preserve unaffected sections byte-identical where practical.

## Content corrections

- **tc-ingester:** replace planned Kafka consumer/DLQ/offset-commit/scheduler badges with the real flow: batch poll with production concurrency 8 → listener → transactional ingest → DB commit → batch offset acknowledgement; exponential infrastructure retry; 23514 → maintainer ensure → retry; real synchronous DLQ with original key/value and reason/exception/source headers. Explain SmartLifecycle phase-0 maintenance before listener polling and scheduled create/drop/cleanup/analyze.
- **Metrics:** document the §3.11 ingest and partition meters and their explicit at-least-once processing semantics: only successfully committed delivery attempts are counted, failed transactional attempts count nothing, while an intentional replay counts another processing attempt even though DB writes stay idempotent. The partition-ahead gauge never goes below zero. Production self-OTLP export is disabled.
- **tc-test-infra:** describe the extended real Kafka helpers: produce with headers, committed/end offsets, group reset, standard topic creation and bounded test support.
- **tc-persistence:** document `countEndingBefore` and why per-table dropped counters count candidates in the same locked transaction immediately before the drop.
- Keep REST controllers marked «запланировано»; do not invent Phase 5 behaviour. Keep all earlier corrected contracts (trace-id cursor, `$kvlist`, microsecond partitions, nullable parent).

## Delivery

- Keep the single-file autonomous-animation design and accessibility behaviour. Update captions/steps/SVG nodes where necessary rather than adding static-only descriptions.
- Footer date 3 December 2026 and commit placeholder `PHASE4_COMMIT`; the orchestrator replaces it with the Phase 4 code commit hash before committing the page separately.
- Verify in real Chromium at desktop/mobile widths: autoplay/full loop, visible-only/hidden pauses, reduced motion, anchors, no JS errors or horizontal overflow.
- Do not edit Java/design/orchestration files, do not commit, and do not start Phase 5.
