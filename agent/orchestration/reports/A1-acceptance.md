# A1 acceptance — ACCEPT

Date: 2026-12-05  
Acceptor: agent-47 (`work-acceptance-reviewer`)

## Verdict

**ACCEPT.** Every item of stage 1 in `agent/design-v2/10-analytics-and-important-traces-plan.md` and every requirement in `agent/orchestration/briefs/A1.md` is satisfied by the actual working tree.

## Verified evidence

- Immutable domain types validate names, ordered unique criteria, operation/trace widget semantics and whole-second retention from 1 second through 365 days.
- The independent review HIGH was fixed: `OPERATIONS + null definition` is valid in both domain and PostgreSQL, non-null blank remains invalid, and `TRACES + definition` remains invalid.
- `003-analytics-and-important-traces.sql` creates all 14 required unpartitioned tables with real primary keys, constraints, indexes and self-contained Russian comments.
- Important rule matches preserve `rule_id`/`rule_name` snapshots without an FK to the mutable rule; deleting an important trace cascades to matches/spans/attributes. Shared resources remain for explicit orphan cleanup.
- Operation metadata deliberately has no FK to short-lived ordinary traces, allowing partial operations after ordinary expiry.
- `003` is included after `001`/`002` and before `900-grants.sql`; ordinary one-hour partition storage is unchanged.
- Least-privilege grants and positive/negative role tests passed for `tc_ingester`, `tc_query`, PUBLIC and owner.
- Required reactor verify passed after the review fix: domain 172 tests, migrator 13 PostgreSQL IT, persistence 2 architecture tests + 33 PostgreSQL IT, test-infra 12 IT; zero failures/errors/skips.
- Conventions checked on actual files: Russian Javadoc/DisplayName, constructor injection, Optional return-only, named JDBC only, UTC and explicit nullable scalar handling.

## Scope

No runtime CRUD, ingest classification, query routing, operation projection, analytics execution or UI was prematurely introduced. No blocker remains. The final independent review is in `agent/orchestration/reports/A1-review.md` with verdict **APPROVE**.
