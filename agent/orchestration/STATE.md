# Orchestration State

Last updated: 2026-12-03 (orchestrator session 2)

## Position

- **Current activity:** Phase 5 — **ACCEPTED** (`reports/5-acceptance.md`), code/docs committed as `268ed6a`; knowledge-base refresh is complete and browser-verified. Phase 5 hand-over is complete.
- **Previous phases:** 0, S, 1, 2, 3 — done through `e311d97` plus review `53ea330`/`677be5d`; Phase 4 ACCEPTED and committed as `e5fa722`/`14e18c4`.
- **Next task packet:** Phase 6 — UI, NOT STARTED; awaits the user's go-ahead after the Phase 5 hand-over.
- **Knowledge base:** agent-9 updated the accepted REST/security/OpenAPI/fallback flows and verified desktop/mobile Chromium behaviour. Footer reflects code commit `268ed6a47f350b4e6a8941ae7706895d0261cb6e`.

## Phase 5 verification

- Final independent review: **APPROVE** (`reports/5-final-review.md`); acceptance: **ACCEPT** (`reports/5-acceptance.md`). All four review findings, the R-03 full-verify failure and final text-block finding are closed.
- Orchestrator and acceptor full `mvn verify`: **BUILD SUCCESS**, all 9 modules, 364 tests, zero failures/errors/skips, all JaCoCo gates green (query-api 97.0 % line / 80.8 % branch).
- R-01…R-09 cover exact REST DTOs/errors, repeated/dotted criteria, stable paging/warnings, key TTL, business operations, production JWT/CORS/CIDRs, real DB timeout, byte+semantic OpenAPI parity and real replica-to-primary fallback.

## Phase 4 verification

- Final review **APPROVE**; acceptance **ACCEPT**; all seven original and two re-review findings closed.
- Final flake gate: **10/10 consecutive runs**, 14 M tests per run. Full reactor: 327 tests green; tc-ingester 97.4 % line / 84.0 % branch.
- M-01…M-08 cover rows-before-offsets, real DLQ, replay, DB outage/recovery, missing partitions, lifecycle ordering/failure, scheduler/counters and no self-tracing. Async tests use `tc_ingester`.

## Deviations log

- 2c → 04 §5.2: link JSON has no `flags` member (domain `SpanLink` has no flags); empty OTLP value stored as JSON `null`.
- Convention fix (2026-12-02): Optional parameters replaced by overloads; field injection removed; nullable schemaUrl annotated. `CONVENTIONS.md` is binding for all briefs.
- Review (2026-12-03): nullable span parent with Optional accessor; trace-id-only pagination; `$kvlist`; microsecond partition names; sub-ms database timeouts and integer-max limits rejected. Details in plan §10.6.
- Phase 4: lifecycle owns immediate maintenance, scheduler initial delay equals its interval; metrics count committed at-least-once processing attempts; per-table drop metrics count in the same locked transaction and increment after commit. Details in §10.7.
- Phase 5: OpenAPI uses `x-attr-criteria` plus explicit ProblemDetail/error/Warning models; fallback health has a Clock-driven TTL and per-pool Hikari binding; Prometheus exposure and allowed CIDRs are configurable; CORS exposes Warning. Details in §10.8 and 03 §4.13.

## Blockers

- (none)

## Agent ledger

| Agent | Type | Layer/task | Status |
|---|---|---|---|
| agent-0 | coder | ingester-side implementer | Phase 4 implementation and review corrections done |
| agent-7 | coder | query-api implementer | Phase 5 REST/security/OpenAPI/fallback and all corrections done |
| agent-9 | coder | knowledge-base agent | Phase 5 flows updated; desktop/mobile Chromium verification green |
| agent-10 | reviewer | Phase 3 review | APPROVE after fixes |
| agent-11 | acceptor | phase gates | Phase 3 ACCEPT; Phase 4 ACCEPT; Phase 5 ACCEPT |
| agent-14 | reviewer | independent reviews | Phases 0–3 corrected; Phase 4 final APPROVE; Phase 5 final APPROVE |
