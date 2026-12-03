# Orchestration State

Last updated: 2026-12-03 (orchestrator session 2)

## Position

- **Current activity:** Phase 6 — **ACCEPTED** (`reports/6-acceptance.md`), code/docs committed as `21fef33`; KB refresh complete and browser-verified. Phase 7-0 demo steps a+b continue (`briefs/7-demo-ab.md`).
- **Previous phases:** 0, S, 1, 2, 3 — done through `e311d97` plus review `53ea330`/`677be5d`; Phase 4 `e5fa722`/`14e18c4`; Phase 5 `268ed6a`/`57301d0`.
- **Next task packet:** Phase 7-0 L-01…L-12 red packet and full Compose/load/README implementation after demo a+b; live UI integration uses accepted Phase 6.
- **Knowledge base:** accepted tc-ui section and Phase 6 gates are complete and browser-verified. Footer reflects code commit `21fef33df65353d9b8a2eba1f032bb623e57c93e`.

## Phase 6 verification

- Independent UI review **APPROVE**; acceptance **ACCEPT**. All six original findings and the residual manual-scroll tab stop are corrected.
- Orchestrator/acceptor: 37 Vitest +6 Chromium tests, ready Lighthouse 100/100/100, 114,573 B runtime JS+CSS gzip, typecheck/generation/build and Docker/nginx smoke green.
- OpenAPI nullability corrected for eight real nullable fields; canonical byte+semantic parity green. Full backend verify: 365 tests, all 9 modules/JaCoCo gates green.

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
| agent-9 | coder | knowledge-base agent | Phase 6 tc-ui section complete; desktop/mobile Chromium verification green |
| agent-10 | reviewer | Phase 3 review | APPROVE after fixes |
| agent-11 | acceptor | phase gates | Phase 3 ACCEPT; Phase 4 ACCEPT; Phase 5 ACCEPT; Phase 6 ACCEPT |
| agent-14 | reviewer | independent reviews | Phases 0–3 corrected; Phase 4 final APPROVE; Phase 5 final APPROVE |
| agent-19 | coder | UI implementer | Phase 6 UI, all review corrections and final gates done |
| agent-20 | reviewer | UI review | Phase 6 final APPROVE; all six findings + residual tab stop closed |
| agent-21 | planner | full-stack demo | 7-0 plan added to plan §9; no files edited by planner |
| agent-22 | coder | demo implementer | running three-service API/test-model steps a+b (`briefs/7-demo-ab.md`) |
