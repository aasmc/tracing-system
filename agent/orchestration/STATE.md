# Orchestration State

Last updated: 2026-12-03 (orchestrator session 2)

## Position

- **Current activity:** Phase 4 — **ACCEPTED** (`reports/4-acceptance.md`), code/docs committed as `e5fa722`; knowledge-base refresh is complete and browser-verified. Phase 4 hand-over is complete.
- **Previous phases:** 0, S, 1, 2, 3 — done and committed through `e311d97`; their review corrections and knowledge-base redesign are `53ea330` and `677be5d`.
- **Next task packet:** Phase 5 — REST API, NOT STARTED; awaits the user's go-ahead after the Phase 4 hand-over.
- **Knowledge base:** agent-9 updated the accepted Phase 4 flows and verified desktop/mobile Chromium behaviour. Footer reflects code commit `e5fa72274626d6b89a0d0ff6cd1dd0cfb693c2fd`.

## Phase 4 verification

- Final independent review: **APPROVE** (`reports/4-final-review.md`); acceptance: **ACCEPT** (`reports/4-acceptance.md`). All seven original and two re-review findings are closed.
- Final flake gate: **10/10 consecutive runs**, each with 14 M integration tests green; evidence in `reports/4-flake-gate.md`.
- Orchestrator and acceptor full `mvn verify`: **BUILD SUCCESS**, all 9 modules, 327 tests, zero failures/errors/skips, all JaCoCo gates green (tc-ingester 97.4 % line / 84.0 % branch).
- M-01…M-08 cover rows-before-offsets, real DLQ, replay, DB outage/recovery, missing partitions, lifecycle ordering/failure, real scheduler/counters and no self-tracing. Async listener/scheduler tests use `tc_ingester`.

## Deviations log

- 2c → 04 §5.2: link JSON has no `flags` member (domain `SpanLink` has no flags); empty OTLP value stored as JSON `null`. Written into the doc.
- Convention fix (2026-12-02): `Optional<SearchCursor>` parameter replaced by overloads; field injection removed from new test classes; `@Nullable` on optional `schemaUrl`. `CONVENTIONS.md` created and made binding for all briefs.
- Review (2026-12-03): nullable `Span.parentSpanId` with `Optional parent()`; trace-id-only stable pagination; `$kvlist`; microsecond partition names; positive database timeouts below 1 ms and integer-max limits rejected. Details in plan §10.6.
- Phase 4 (2026-12-03): scheduler initial delay equals the maintenance interval because SmartLifecycle phase 0 owns startup maintenance; metrics use explicit at-least-once processing semantics (committed attempts, not unique inserted rows); per-table dropped counters use count-before-drop in the same locked transaction and increment after commit. Details in plan §10.7 and docs 03/04.

## Blockers

- (none)

## Agent ledger

| Agent | Type | Layer/task | Status |
|---|---|---|---|
| agent-0 | coder | ingester-side implementer | Phase 4 implementation and all review corrections done; full reactor green |
| agent-7 | coder | query-api implementer (Phase 3) | Phase 3 done; standing implementer |
| agent-9 | coder | knowledge-base agent | Phase 4 flows updated; desktop/mobile Chromium verification green |
| agent-10 | reviewer | Phase 3 review | APPROVE after fixes |
| agent-11 | acceptor | phase gates | Phase 3 ACCEPT; Phase 4 ACCEPT |
| agent-14 | reviewer | independent reviews | Phases 0–3 findings corrected; Phase 4 final APPROVE |
