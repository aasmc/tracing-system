# A4 acceptance — ACCEPT

Date: 2026-12-05  
Acceptor: agent-47 (`work-acceptance-reviewer`)

## Verdict

**ACCEPT.** All A4/stage-4 requirements and both independent-review HIGH findings are closed against actual code and real PostgreSQL/JWT/concurrency tests.

## Evidence

- Routing selects exactly one live store per trace ID using `important_trace.expires_at > now`; batch summaries split IDs and never unconditionally UNION copies. Span lookup deduplicates by trace ID with important priority; important resources take priority and ordinary resources fill missing hashes only.
- Ordinary search retains its required criteria, one-hour clamp/warnings and cursor semantics. Important search supports empty criteria, AND across spans, rule/errorsOnly/from/to filters and stable trace-ID keyset without the ordinary clamp.
- Existing trace/span endpoints read important data after physical ordinary deletion, including important resources. Ordinary expired traces return 404.
- Both review findings are fixed: important span lookup joins the live registry, so expired data is hidden before physical cleanup; `QueryTransactions.read` uses one read-only PostgreSQL REPEATABLE READ snapshot for routing, spans, summaries, metadata and resources.
- Four controlled `QuerySnapshotIT` tests prove no false 404, missing summary or lost batch IDs under cleanup/ordinary-drop/important-commit interleavings. Timeout and existing error mappings remain green.
- Historical matched-rule labels survive actual rule deletion. Stats enforce default 24h/max 168h, stable invalid/too-large errors and zero error rate for zero total.
- Additive `important`, nullable `expiresAt`, `matchedRules` DTO metadata and 14-path canonical/runtime OpenAPI parity are green.
- Full verify: query-api 103 IT, persistence 48 PostgreSQL IT + 2 architecture tests, domain 172, test-infra 12 IT; zero failures/errors/skips and coverage gates passed.
- Constructor injection, Optional return-only, Russian Javadoc/DisplayName, named JDBC, UTC and explicit scalar handling were checked on actual files.

Final independent review: `agent/orchestration/reports/A4-review.md`, **APPROVE**.
