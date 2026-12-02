# Orchestration State

Last updated: 2026-12-02 (orchestrator session 1)

## Position

- **Current phase:** Phase 3 — Application: ACCEPTED (2026-12-02, acceptor agent-11). Plan §5 ticked, §10.5 written.
- **Previous phases:** 0, S, 1, 2 — done and committed.
- **Next task packet:** Phase 4 — Messaging and scheduling (4a-1 Kafka config/listener/scheduler, 4b-1 KafkaProbe/KafkaTopicsFixture, then M-01…M-08).
- **Knowledge base:** `docs/knowledge-base/index.html` built by agent-9 (skill `.agents/skills/tcs-knowledge-base`); refresh after each accepted phase.

## Baseline verification (2026-12-02)

- `mvn verify` in `tcs-v2`: green (all 9 modules, 36 s).
- Committed: `3980a2d` Phase 1 (domain model), `3b483bf` orchestration system. Tree clean.

## Deviations log

- 2c → 04 §5.2: link JSON has no `flags` member (domain `SpanLink` has no flags); empty OTLP value stored as JSON `null`. To be written into the doc in step d.
- Convention fix (2026-12-02): `Optional<SearchCursor>` parameter replaced by overloads; field injection removed from new test classes; `@Nullable` on optional `schemaUrl`. `CONVENTIONS.md` created and made binding for all briefs.

## Blockers

- (none)

## Agent ledger

| Agent | Type | Layer/task | Status |
|---|---|---|---|
| agent-0 | coder | ingester-side implementer (Phases 2–3) | Phase 3 done; standing implementer |
| agent-7 | coder | query-api implementer (Phase 3) | Phase 3 done; standing implementer |
| agent-9 | coder | knowledge-base agent | v1 built; resume for post-phase refreshes |
| agent-10 | reviewer | Phase 3 review | APPROVE after fixes |
| agent-11 | acceptor | Phase 3 gate | ACCEPT |
