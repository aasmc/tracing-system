# Report 4-review-fix-2 — close Phase 4 re-review findings

**Status:** DONE (non-compliant tests removed; all scenarios moved to real full-context ITs; full verify green)

## What changed

**Removed (finding 1):** `PartitionMaintainerAheadTest`, `StartupPartitionMaintenanceTest` and the dedicated `StubPartitionRepository` are deleted; no replacement plain `*Test` classes were created outside tc-domain. The `partition` test package now holds only `StartupOrderObserver`.

**Gauge states in real ITs (finding 2)** — all four read the production gauge bean (`tcs.partitions.ahead` registered by the real `PartitionMaintainer`) against Testcontainers PostgreSQL:
- `PartitionMaintainerIT.given_coverageAhead_when_gaugeRead_then_secondsBeyondNow` — future coverage: after `runOnce` at a set clock, the gauge equals `Duration.between(clock, coveredUntil())` seconds and is positive (expected value computed live from the repository, so the test is order-independent in the shared database).
- `PartitionMaintainerIT.given_exhaustedCoverage_when_gaugeRead_then_zero` — clock set to `coveredUntil() + 1 day` (dynamic, deterministic): gauge is 0, not negative.
- `PartitionMaintainerIT.given_noPartitions_when_gaugeRead_then_zero` — all partitions dropped and the registry emptied via the superuser probe: gauge is 0; coverage is restored in `finally` by `maintainer.runOnce()` at real now.
- `PostgresOutageIT` — during the existing docker pause the gauge is read on the test thread: the coverage query cannot get a pooled connection (listener retries hold the pool; Hikari borrow times out), the supplier catches `DataAccessException` and the gauge returns 0 — the scrape does not fail. PostgreSQL is always unpaused in `finally`; the test takes ~41 s because the read blocks until the pool timeout, which is the real behaviour being pinned.

**Startup failure in full-context `StartupIT` (finding 3):** new test `given_startupMaintenanceFails_when_contextStarts_then_listenerNeverStarts` launches a child Spring Boot application via `SpringApplicationBuilder` (main context stays healthy). The child context contains the real `StartupPartitionMaintenance` wired to a failing `PartitionMaintainer` test double (`runOnce` throws `IllegalStateException("database is down")`, the allowed failure double) and a `ListenerPhaseStandIn` SmartLifecycle at `AbstractMessageListenerContainer.DEFAULT_PHASE` — the exact phase constant of the real Kafka listener containers (`Integer.MAX_VALUE − 100`), not the same phase as maintenance and not a plain `AnnotationConfigApplicationContext`. Assertions: `run()` throws with root cause `IllegalStateException("database is down")` and the stand-in never started — a phase-0 failure aborts refresh before the real Kafka container phase. The child context is closed by `SpringApplication` on failure; the shutdown hook is disabled and the stand-in is a test-local instance, so cleanup is complete.

**Preserved (finding 4):** the `StartupOrderObserver` normal-start proof (phase-1 observation: maintenance completed, coverage present, no container running) and all production corrections from the previous packets are untouched — **no production changes in this packet**.

## Incidents while fixing

- A nested `@SpringBootConfiguration` for the child context broke every `@IngesterIT` class: Boot's `AnnotatedClassFinder` scans the test package and failed with "Found multiple @SpringBootConfiguration annotated classes". The child source is now a plain nested class without stereotypes (its `@Bean` methods run in lite mode); the test bootstrapper only auto-detects annotated nested config classes, so the main context never sees the failing beans.
- Boot 4 rejects a source-less `SpringApplicationBuilder` ("No sources defined" in `prepareContext`), hence the plain-class source above.

## Verification

- Focused: `StartupIT` 3/3, `PartitionMaintainerIT` 6/6, `PostgresOutageIT` 1/1 — all green (green-on-entry: the production behaviour was already correct; the previous packet's mutation run remains the red evidence for the startup ordering).
- `mvn spotless:apply` clean; full `cd tcs-v2 && mvn verify` — **BUILD SUCCESS, 327 tests, 0 failures** (tc-domain 147; tc-test-infra 12; tc-persistence 35; starter 38; tc-schema-migrator 7; tc-ingester 49 = 43 IT + 6 unit; tc-query-api 39), all JaCoCo coverage gates met.

## Follow-ups

- The orchestrator reruns the 10-times flake gate on this final diff. No commit, no knowledge-base update, no Phase 5 work in this packet.
