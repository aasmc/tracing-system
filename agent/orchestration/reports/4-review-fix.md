# Report 4-review-fix — independent Phase 4 review findings

**Status:** DONE (all seven findings fixed with regression tests; full verify green)

## What changed per finding

1. **Concurrency 8.** `IngesterKafkaConfiguration.otlpContainerFactory` is now configured through Boot's `ConcurrentKafkaListenerContainerFactoryConfigurer` first (typed like Boot's own config: `ConcurrentKafkaListenerContainerFactory<Object, Object>`), then applies batch/AckMode.BATCH/error handler; `spring.kafka.listener.concurrency: 8` added to production `application.yaml`. Regression: `IngesterApplicationIT.given_productionConfiguration_when_containerCreated_then_concurrencyEight` asserts `getConcurrency() == 8` on the real container from `KafkaListenerEndpointRegistry`. **Red before fix:** expected 8 but was 1 (factory default).
2. **Replay metrics = at-least-once processing.** Chosen semantics (orchestrator decision): counters/timer/size measure successfully committed delivery attempts, not unique rows; failed transactional attempts count nothing. This was already the 4d behavior, so the extended M-03 is **green-on-entry**: `ReplayIT` now asserts no duplicate DB rows/DLQ *and* the intentional +1 re-count of `tcs.ingest.records{accepted}`/`tcs.ingest.spans` after the group reset. Semantics pinned in `IngestMetrics` Javadoc and design 03 §3.11 (deviation note; no delivery-receipt table).
3. **Gauge clamp.** `tcs.partitions.ahead` is `max(0, seconds)`. New unit test `PartitionMaintainerAheadTest` (no containers, stub repository + `SimpleMeterRegistry`): future coverage → 1800 s, exhausted → 0, no partitions → 0, DB down → 0 and the gauge read does not throw. **Red before fix:** exhausted coverage expected 0.0 but was −300.0.
4. **Duration binding.** `IngesterProperties.Ingest` rejects zero/negative and positive sub-millisecond `dead-letter-send-timeout` and `retry-max-interval`. `IngesterPropertiesBindingTest` covers each boundary plus a valid 1 ms control for both properties. **Red before fix:** `0s`/`500us` bound successfully and the context started (expected `hasFailed`).
5. **M-06 proof.** New test-only `StartupOrderObserver` (SmartLifecycle phase 1 — after phase-0 maintenance, before the containers' phase `Integer.MAX_VALUE − 100`) records: maintenance bean `isRunning`, partition coverage, and whether any listener container is already running. `StartupIT` asserts maintenance completed, coverage exists before polling, and no container was running — not satisfiable by 23514 recovery, which happens on the listener thread strictly after container start. New surefire `StartupPartitionMaintenanceTest` proves with a real `AnnotationConfigApplicationContext` that a maintenance exception aborts refresh and a default-phase (listener stand-in) bean never starts. **Mutation run (red proof):** with `StartupPartitionMaintenance.start()` reduced to a no-op, the observer test went red ("партиции созданы до начала опроса") while the end-to-end test stayed green via 23514 recovery — exactly the reviewer's gap; mutation reverted.
6. **Async roles.** `RoleSwitchingDataSource` gained an optional default role (plain ThreadLocal preserved, no InheritableThreadLocal); the ingester test datasource defaults to `tc_ingester`, so Kafka-listener/scheduler/lifecycle threads run under the production role while explicit `TestRoles` overrides and the independent superuser probes are unchanged (persistence/query-api callers keep the old constructor). Test-only `AsyncRoleProbe` + transparent `@Primary` decorators of `SpanBatchWriter` (listener path) and `PartitionRepository.tryLock` (scheduler path) record `current_user`/`current_role` via named JDBC; `OtlpRecordListenerIT` asserts consumer threads (`…-C-N`) run as `tc_ingester`, `SchedulerIT` asserts `scheduling-` threads do. **Red before fix:** expected `tc_ingester` but was the container superuser on both paths.
7. **M-07 exact counters.** `SchedulerIT` asserts exact before/after values for both `table=span` and `table=trace_attribute` (+2 each); `PartitionMaintainerIT.given_parentLocked…` asserts no counter increment after the lock-timeout rollback (**green-on-entry** — 4d already counted post-commit).

## Incidents found while fixing

- **Observer self-defeat (F5):** the first observer version constructor-injected `KafkaListenerEndpointRegistry`; `DefaultLifecycleProcessor.doStart` starts a bean's declared dependencies before the bean regardless of phase, so the registry (and containers) started inside phase 1 and the observation was always "already running". Fixed by looking the beans up from the `ApplicationContext` inside `start()` (documented in the observer's Javadoc). Production wiring is unaffected (no lifecycle bean depends on the registry).
- **M-07 exactness (F7):** the first version of the exact-count assertion was non-deterministic (`expected 2.0 but was 4.0`): grid alignment of the wall clock changes how many partitions `ensure` creates, and startup-created partitions around real "now" leak under the drop boundary. Fixed by pinning the test clock to a grid-aligned instant two hours in the past (startup partitions can never match the boundary) and moving the coverage-advance beyond the startup coverage. Side effect: the post-advance tick drops partitions of cached contexts older than real-now−1m — safe because every later test re-creates its partitions (`ensure` in `@BeforeEach`/`runOnce`/startup maintenance).

## Verification

- Focused red pass (before fixes): F1, F3, F4, F6 red as listed above; F2/F7 green-on-entry; F5 red via mutation run.
- Focused green pass after fixes: 10 surefire + 14 IT, all green.
- `mvn spotless:apply` clean; full `cd tcs-v2 && mvn verify` — **BUILD SUCCESS, 329 tests, 0 failures** (tc-domain 147; tc-test-infra 12; tc-persistence 35; starter 38; tc-schema-migrator 7; tc-ingester 51 = 39 IT + 12 unit; tc-query-api 39), all JaCoCo coverage gates met. All previously green M-01…M-08 behaviours preserved.

## Deviations

- SchedulerIT clock is pinned to a grid-aligned past instant instead of "now" (determinism, see incidents).
- `StartupOrderObserver` uses `ApplicationContext` lookups instead of constructor injection (see incidents) — test-only code.
- The listener/scheduler role assertions live in `OtlpRecordListenerIT`/`SchedulerIT` via test-only decorators in `IngesterTestConfiguration`; production code unchanged except the `RoleSwitchingDataSource` overload.

## Follow-ups

- The previous 10-run flake gate is invalid for this diff — the orchestrator should repeat it before commit. No commit, no knowledge-base update, no Phase 5 work in this packet.
