# Brief <step-id> — <short title>

## Goal

<one paragraph: what must exist when this packet is done>

## Scope

- Module(s): <e.g. tcs-v2/tc-persistence>
- Packages: <exact packages>
- Files to create/change: <exact paths, or "derive from contracts below">
- Out of scope: <what the worker must NOT touch>

## Contracts (quoted from design docs — sufficient, do not re-read the docs)

<excerpts from 03/04/05/06 relevant to this packet: signatures, table DDL, behaviours>

## Test model / tests

<Test ids to implement, expected red/green state, fixtures to build>

## Rules

- TDD rules T1–T13 and DoD from `agent/design-v2/09-implementation-plan.md` §0.3–§0.4.
- `CLAUDE.md` code rules: KISS/DRY/YAGNI; self-contained Javadoc (no ADR/design/plan citations); no test ids in `@DisplayName`; `-Werror`; run `mvn spotless:apply` before finishing.
- Verify with: `<exact mvn command>`. Docker is available for Testcontainers.

## Report

Write the result to `agent/orchestration/reports/<step-id>.md` using `reports/_template.md`, and return it verbatim as your final message. Cap: ~50 lines.
