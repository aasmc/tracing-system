# Phase 4 re-review (agent-14, 2026-12-03)

**Verdict:** CHANGES REQUIRED. All seven original production findings are resolved; two test-related findings remain.

1. **MEDIUM — T1 testing convention.** New `PartitionMaintainerAheadTest` and `StartupPartitionMaintenanceTest` are plain `*Test` classes outside tc-domain, using a stub/`AnnotationConfigApplicationContext` instead of full-context `@IngesterIT`; `StubPartitionRepository` exists only for them. Previously accepted exceptions (golden byte comparison and ApplicationContextRunner binding) do not cover these scenarios. Move them to real full-context `*IT` classes.
2. **LOW — wrong listener stand-in phase.** `StartupPartitionMaintenanceTest.listenerStandIn` does not override `getPhase()`, so it shares phase 0 with startup maintenance rather than modelling the late Kafka listener. Use the actual Kafka phase or verify the real listener container.

## Original findings verified resolved

- Boot configurer + production concurrency 8 and real-container assertion.
- Explicit at-least-once processing metrics, M-03 replay assertion and design note.
- Non-negative partition-ahead gauge; only its test form is non-compliant.
- DLQ/retry duration binding boundaries.
- Normal startup ordering proved independently of 23514 recovery.
- Asynchronous default `tc_ingester` role with real listener/scheduler assertions.
- Exact per-table dropped counters and no increment after rollback.

No additional production regressions found. No files edited and no builds run by the reviewer.
