# Independent Phase 4 review (agent-14, 2026-12-03)

**Verdict:** CHANGES REQUIRED. Read-only review; no files changed and no build run by the reviewer. Full report returned to the orchestrator; findings below preserve its evidence and recommendations.

1. **MEDIUM — listener concurrency is 1 instead of 8.** `IngesterKafkaConfiguration` custom factory does not call `setConcurrency`, and `application.yaml` has no `spring.kafka.listener.concurrency: 8`. Only one consumer thread serves the 24-partition production topic. Use Boot's factory configurer/properties, retain custom batch/ack/error handling and test actual container concurrency.
2. **MEDIUM — post-commit metrics still count replayed deliveries.** `IngestMetrics.batchCommitted` increments accepted/spans/attributes/too-long and batch measurements after every successful transactional replay, although idempotent writes insert no rows. M-03 checks only DB/DLQ idempotence. Choose either explicit at-least-once processing-metric semantics or transactional delivery receipts; extend M-03 to pin the choice.
3. **LOW — `tcs.partitions.ahead` can become negative.** `PartitionMaintainer` returns `Duration.between(now, coveredUntil).toSeconds()` after coverage is exhausted. Clamp to zero and cover future/exhausted/missing/DB-error states.
4. **LOW — non-positive/sub-ms DLQ/retry durations pass binding.** `retry-max-interval=0s` creates a hot infinite retry loop; non-positive `dead-letter-send-timeout` makes every publication fail immediately. Reject zero/negative and positive `<1 ms` values with binding tests.
5. **MEDIUM — M-06 does not distinguish startup maintenance from 23514 recovery.** Deleting `StartupPartitionMaintenance` would still let the test pass through listener recovery. Observe the actual sequence startup-run completion → listener polling/assignment with a test-only lifecycle observer; also verify startup failure prevents listener startup.
6. **MEDIUM — asynchronous M-test paths run as superuser.** `TestRoles` is a plain ThreadLocal, absent on Kafka/scheduler/lifecycle threads; `RoleSwitchingDataSource` then resets to the container superuser. Default the ingester test datasource to `tc_ingester` when no explicit override exists; keep independent superuser probes. Do not use InheritableThreadLocal.
7. **LOW — M-07 does not pin per-table counters or rollback behaviour.** `registry.find(...).counter()` selects only one counter and checks merely positive. Assert exact before/after values for `span` and `trace_attribute`, and no increment after lock-timeout rollback.

## Checked without additional findings

- DB commit precedes listener return and batch offset acknowledgement; outage tests prove no offset commit during DB failure.
- Exponential infinite infrastructure retry and 23514 recovery work; DLQ preserves original key/value and all headers.
- Replay is DB-idempotent; lifecycle phase and delayed scheduler tick match design, but M-06 proof needs strengthening.
- Dropped count/drop execute under one lock and counters increment after commit; self-tracing is disabled.
- New JDBC uses named parameters; constructor injection and Russian comments/DisplayName hold.

## Orchestrator decision on finding 2

Use **at-least-once processing metrics**: counters/timers measure successfully committed delivery attempts, not unique inserted rows. Replay after a DB commit is a new processing attempt and intentionally increments them; failed transactional attempts do not. This avoids a new delivery-receipt schema outside the phase scope. Pin the semantics in code/design/knowledge base and M-03.
