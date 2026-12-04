# TCS v2 — Agent Orchestration System

A multi-agent setup that executes `agent/design-v2/09-implementation-plan.md` with minimal human involvement and minimal token spend.

## Roles

| Role | Agent type | Responsibility |
|---|---|---|
| Orchestrator | main session | Picks the next task from the plan, writes briefs, dispatches workers, accepts reports, ticks plan checkboxes, updates `STATE.md`, commits per phase, escalates to the human |
| Scout | `explore` subagent | Read-only reconnaissance when a brief lacks facts about the codebase |
| Implementer | `coder` subagent | TDD steps a–e of a layer; one agent per layer, kept alive via `resume` |
| Reviewer | `java-kotlin-spring-reviewer` subagent | Cold review of the layer's diff after step d |
| Acceptor | `work-acceptance-reviewer` subagent | Phase gate: verifies every plan checkbox of the phase |
| Knowledge-base maintainer | `coder` subagent resumed across phases | Updates the single-file HTML knowledge base using the project `tcs-knowledge-base` skill; verifies it in a real browser |

## Pipeline per layer (TDD steps a–e)

1. **Step a — API**: implementer writes interfaces/records/Javadoc with `UnsupportedOperationException` bodies; compiles.
2. **Step b — test model**: same implementer (`resume`), builders/fixtures compile.
3. **Step c — tests red**: same implementer; report lists failing test ids and reasons (must fail for the right reason).
4. **Step d — implement**: same implementer; report carries the `mvn verify` summary.
5. **Step e — review**: reviewer (cold, reads the diff) → findings go back to the implementer via `resume` → re-verify. Save the final verdict as `reports/<step>-review.md`.
6. **Phase gate**: acceptor checks the phase's checkboxes against reality → save its verdict as `reports/<phase>-acceptance.md` → orchestrator ticks the plan, updates `STATE.md`, commits (`TCS v2 Phase N: …`), reports to the human.

## Token economy rules

- One implementer per layer, continued via `resume`; no cold restarts for fixes.
- Briefs quote only the contract excerpts needed — never "read the whole design doc".
- Builds and tests run inside subagents; only status + failing test names come back.
- Reports are capped (~50 lines): `DONE/BLOCKED`, files touched, test status, deviations, follow-ups.
- The orchestrator does not duplicate routine worker searches, but always verifies acceptance evidence and reads the actual diff when reviewing or correcting a phase.
- Parallelism (swarm) only for genuinely independent packets (e.g. `tc-ingester` vs `tc-query-api` in Phase 3 after the shared API step; Phase 6 UI vs backend phases).

## Human involvement

- Standing user instruction (2026-12-03): no human review/checkpoint is required at phase gates; execute the whole plan autonomously. The orchestrator still requires independent review, acceptance, verification and commits before marking work done.
- Escalate only a genuine external blocker that cannot be resolved locally within the plan; otherwise decide documented technical trade-offs autonomously.
- Git: one commit per accepted phase; a user-requested review/knowledge-base correction may be a separate commit. Workers never commit.

## Files

- `STATE.md` — living state: current phase/step, done, deviations, blockers. Survives context compaction; the orchestrator re-reads it first in every new session.
- `briefs/<step-id>.md` — one brief per task packet (template: `briefs/_template.md`).
- `reports/<step-id>.md` — worker reports (format: `reports/_template.md`); review and acceptance verdicts use the same directory with `-review`/`-acceptance` suffixes.
- `.agents/skills/tcs-knowledge-base/SKILL.md` — binding content, animation, design and browser-verification rules for the knowledge-base maintainer.

## Rules every brief must carry

- TDD rules T1–T13 and the Definition of Done from plan §0.3–§0.4.
- `agent/orchestration/CONVENTIONS.md` — Java/Spring best practices; the reviewer checks every diff against it.
- Code rules from `CLAUDE.md`: KISS/DRY/YAGNI; self-contained Javadoc (no citations of ADRs, design sections, use cases or plan items); no test ids in `@DisplayName`; compiler `-Werror`; Spotless (`mvn spotless:apply` before finishing).
- Exact module paths and package names; the worker must not roam outside the brief's scope without reporting it.
