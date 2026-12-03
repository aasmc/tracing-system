# Brief 4-review-fix — correct independent Phase 4 review findings

## Goal

Fix all seven findings in `reports/4-review.md` with regression tests. The previous 10-run gate is now invalid for the final diff and must be repeated by the orchestrator after this packet.

## Required changes

1. **Concurrency:** configure the batch container factory through Boot's configurer/properties and set `spring.kafka.listener.concurrency: 8`, preserving batch AckMode/error handler. Add a real listener-container assertion that concurrency is 8 in production configuration (test-specific lower values are acceptable only when explicitly overridden).
2. **Replay metrics:** implement the orchestrator's chosen **at-least-once processing semantics**, not delivery receipts. Counters/timer/size count successfully committed delivery attempts, not unique inserted rows; failed transactional attempts count nothing. Extend M-03 to assert no duplicate DB/DLQ rows and the intentional processing-counter increment after replay. Update relevant Javadoc and design 03 §3.11 with concise deviation wording.
3. **Gauge:** clamp `tcs.partitions.ahead` to `max(0, seconds)`. Test future coverage, exhausted coverage, no partitions and DB unavailable without breaking meter scrape.
4. **Durations:** reject zero/negative and positive sub-millisecond `dead-letter-send-timeout` and `retry-max-interval` during binding. Extend `IngesterPropertiesBindingTest` for each boundary and a valid 1 ms control.
5. **M-06 proof:** add a test-only lifecycle/assignment observer proving startup maintenance completes before listener polling/assignment; the test must not be satisfiable solely by 23514 recovery. Also prove a startup-maintenance exception prevents listener startup. Keep the real fresh-schema end-to-end test.
6. **Async roles:** make the ingester test datasource default to `tc_ingester` when the worker thread has no explicit `TestRoles` override. Preserve explicit fixture overrides and independent superuser probes; do not use InheritableThreadLocal. Add an assertion from the actual listener/scheduler path that `current_user`/`current_role` is `tc_ingester` (a temporary test-only observer/repository query is acceptable; named JDBC only).
7. **M-07 counters:** assert exact before/after values for both `table=span` and `table=trace_attribute`; add no-increment assertions to the lock-timeout/rollback scenario.

## Constraints

- TDD: run each new/strengthened regression red against the old behaviour where practical and record the red reason.
- Do not weaken existing assertions, mock containers, introduce InheritableThreadLocal, or add a delivery-receipt table.
- Russian comments/Javadoc/DisplayName, constructor injection, text blocks, named JDBC, Optional return-only.
- No Phase 5 work and no knowledge-base edit in this packet.

## Verification/report

- Focused M/property tests, `mvn spotless:apply`, then full `cd tcs-v2 && mvn verify` with coverage gates.
- Write `agent/orchestration/reports/4-review-fix.md` per template with red reasons, exact totals and deviations. Return it verbatim. Do not run the 10-times gate and do not commit.
