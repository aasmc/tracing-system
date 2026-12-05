# A3 acceptance — ACCEPT

Date: 2026-12-05  
Acceptor: agent-47 (`work-acceptance-reviewer`)

## Verdict

**ACCEPT.** All stage-3 requirements and all findings from independent review and the first acceptance pass are closed. No blocker remains.

## Evidence

- Revision snapshots are immutable, double-read revision with bounded retry prevents mixed rule/criteria snapshots, and failures retry the batch rather than disabling rules.
- Classification uses the exact persisted indexed attributes, AND within a rule and OR across rules, including criteria in different spans.
- Full spans/attributes/resources are copied set-based in the ordinary ingest transaction; rollback and replay preserve atomicity/idempotence and offsets remain after successful rows.
- Existing unexpired traces keep receiving late spans after rule disable/delete. Full-trace first/last/error stats are used; errors latch. Backfill is bounded, versioned by rule and published only after commit.
- Cleanup deletes expired traces in bounded batches with dependent rows and orphaned resources, with before/equal expiry boundary coverage. Metrics follow post-commit semantics.
- The five review fixes are covered by regressions: full-trace stats, rollback-safe backfill, versioned cursor, consistent revision snapshot and exact expiry boundary.
- Final A3-EXP-01 fix maps unexpired trace IDs to stored `important_trace.first_received_at`; a new rule after ordinary drop calculates expiry from the original receipt, not the late span. Real PostgreSQL/Kafka regression proves ordinary drop → new rule → late span with unchanged first receipt and `firstAt + 5h` expiry.
- Full `mvn -pl tc-ingester -am verify`: **BUILD SUCCESS, 347 tests, zero failures/errors/skips**, all coverage gates passed. Targeted new regression and retention IT: 2/2 green.
- Final independent review in `A3-review.md`: **APPROVE**.
