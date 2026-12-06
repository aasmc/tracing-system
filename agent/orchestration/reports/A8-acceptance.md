# A8 acceptance — ACCEPT

Base: `fe8c18c`. Acceptor: agent-47 (`work-acceptance-reviewer`).

**ACCEPT.** All stage-8 requirements and both review findings are closed.

- Reader `/important` provides accessible trace/operation tabs, URL deep links, server-provided important default/presets/max, stats, rule/definition/errorsOnly filters and bounded keyset pagination.
- Tables show matched rules, expiry, primary values, available/error counts and important/partial/truncated states. Errors use text/icon plus color and accessible labels.
- Drill-down reuses existing waterfall/timeline through supported contracts. Trace details show importance, historical rule labels and expiry; operation details show separate important and partial badges plus explanation of omitted expired ordinary members.
- The review spoofing defect is fixed by authoritative non-null `BusinessOperationView.important`, computed from live routed important members. Ordinary, non-partial important, partial, last-expiry and empty semantics have backend/HTTP tests. UI never trusts `?important=true` or equates partial with important.
- Canonical OpenAPI/generated client are synchronized; negative spoofed/ordinary and positive copied non-partial/chip regressions are green.
- Final checks: UI 71/71 unit, 11/11 Chromium, accessibility 100 on all six screen variants, typecheck/build successful; backend query-api 120 IT with zero failures/errors/skips. Previous regressions remain green.
- Live shortened-retention E2E, demo seeding, KB and broad documentation remain A9 as planned.

Final independent review: `agent/orchestration/reports/A8-review.md`, **APPROVE**. No blocker remains.
