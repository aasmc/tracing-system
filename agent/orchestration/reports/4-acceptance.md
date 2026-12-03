# Phase 4 acceptance gate (acceptor, 2026-12-03)

**Verdict: ACCEPT.**

Scope: plan §6 and design 03 §3 of `agent/design-v2`, brief `briefs/4e.md`, reports `4a.md`, `4c.md`, `4d.md`, `4-review.md`, `4-rereview.md`, `4-review-fix.md`, `4-review-fix-2.md`, `4-final-review.md`, `4-flake-gate.md`. Every item below was verified against the actual code and an independent gate-run build, not taken from the reports.

## 1. 4a/4b — messaging layer and fixtures: CONFIRMED

- `kafka/IngesterKafkaConfiguration.java`: factory configured through Boot's `ConcurrentKafkaListenerContainerFactoryConfigurer` first, then batch listener, `AckMode.BATCH`, `DefaultErrorHandler` over `ExponentialBackOff(500 ms, ×2, max = tcs.ingest.retry-max-interval)` with unlimited attempts. Concurrency 8 via `spring.kafka.listener.concurrency: 8` in production `application.yaml:11`; asserted on the real container in `IngesterApplicationIT.given_productionConfiguration_when_containerCreated_then_concurrencyEight`.
- `kafka/OtlpRecordListener.java`: batch `@KafkaListener` delegating to `IngestService`; SQLSTATE `23514` detected by walking the cause chain (correct — Spring maps all `23xxx` to `DataIntegrityViolationException`), `PartitionMaintainer.ensureNow()` + rethrow for the container retry. Offset contract (rows before offsets) pinned in Javadoc and proven by M-01.
- `kafka/KafkaDeadLetterPublisher.java`: real synchronous DLQ — original key/value, all four headers (`tcs-dlq-reason`, `tcs-dlq-exception`, `tcs-dlq-source-partition`, `tcs-dlq-source-offset` as public constants), send bounded by `tcs.ingest.dead-letter-send-timeout`, failure throws and fails the batch.
- Lifecycle: `StartupPartitionMaintenance` (SmartLifecycle phase 0, `start()` runs `runOnce()`) provably finishes before the Kafka containers' default phase; `PartitionMaintenanceScheduler` `@Scheduled` with fixedDelay and initialDelay = `tcs.retention.maintenance-interval`; `IngesterConfiguration` wires everything in main code (Clock, decoder, builder, cache, service, real DLQ, maintainer, lifecycle, scheduler, `@EnableScheduling`, `@Import` persistence adapters). Consumer settings per 03 §3.4 in `application.yaml` (group `tc-ingester`, String/byte[] deserializers, `max-poll-records=500`, `read_committed`, fetch tuning).
- Fixtures (4b-1): `KafkaTopicsFixture.createStandardTopics()` creates `otlp-traces` + `otlp-traces.dlq`; `KafkaProbe` gained `send(topic, String key, value, headers)`, `committedOffsets(group, topic)`, `resetToBeginning(group, topic)`, `endOffsets(topic)` (tc-test-infra, lines 49–160); `MessagingITSupport` wraps them with bounded Awaitility waits (30 s deadline, no fixed sleeps).

## 2. M-01…M-08 — every plan behaviour has a real IT with meaningful assertions: CONFIRMED

| Id | Verdict | Evidence (assertions read, not just class names) |
|---|---|---|
| M-01 | ✅ | `OtlpRecordListenerIT.given_recordsInTopic_when_consumed_then_rowsBeforeCommittedOffsets`: rows awaited, then committed offsets awaited, then rows re-asserted without waiting (offsets ⇒ rows exist); metric deltas +2 accepted/+2 spans/+1 attribute; consumer threads (`…-C-`) run as `tc_ingester`. Batch timer/summary presence asserted in a second test |
| M-02 | ✅ | `given_poisonRecord_when_consumed_then_realDeadLetterWithHeaders`: `tc.test.recording-dlq=false` so the real `KafkaDeadLetterPublisher` publishes; DLQ record read back with original key/bytes and all four headers (`UNDECODABLE`, non-blank exception/partition/offset); the valid record after the poison one is written |
| M-03 | ✅ | `ReplayIT`: containers stopped → `resetToBeginning` → restarted; offsets re-committed, span count still 1, DLQ empty; at-least-once metric semantics pinned (+1 accepted/+1 spans on the replay) per the orchestrator decision and 03 §3.11 deviation |
| M-04 | ✅ | `PostgresOutageIT`: `pauseContainerCmd` on the shared PostgreSQL; bounded negative assertion (`Awaitility.during(5 s)`) that no offsets commit; lag evidenced via `endOffsets > 0`; gauge reads 0 during the outage without breaking the scrape; `unpause` in `finally`; after resume the row exists exactly once and offsets advance |
| M-05 | ✅ | `MissingPartitionIT`: partitions covering now dropped by hand; 23514 → `ensureNow()` → retry; row exactly once, partitions recreated covering now; counters +1 (not +2) — guards the post-commit metric semantics through a real failed-then-retried batch |
| M-06 | ✅ | `StartupIT`: record produced and all partitions + `tc.data_partition` rows deleted in static setup before context start; row written and offsets committed; `StartupOrderObserver` (phase 1, between maintenance phase 0 and container phase) proves maintenance completed and coverage existed before any listener ran — not satisfiable by 23514 recovery (mutation-tested red in `4-review-fix.md`); `given_startupMaintenanceFails…` boots a child context whose real `StartupPartitionMaintenance` fails and asserts a stand-in at `AbstractMessageListenerContainer.DEFAULT_PHASE` never starts |
| M-07 | ✅ | `SchedulerIT` (interval 2 s): the scheduled run — not `runOnce()` — drops the two expired partitions per table (exact per-table counter before/after values, +2 each) and creates coverage; advancing the clock past the startup coverage moves `coveredUntil` on the next tick; gauge positive; `scheduling-` threads run as `tc_ingester`; clock frozen to 2000-01-01 in `@AfterEach` instead of `@DirtiesContext` (documented container-restart hazard) |
| M-08 | ✅ | `SelfTracingIT`: `management.tracing.export.otlp.enabled=false` in production `application.yaml:28-33` (asserted via Environment) and the topic contains exactly the one fixture record after consumption |

## 3. Metrics vs design 03 §3.11: CONFIRMED

- Every §3.11 meter exists with the pinned name/type/tags: `IngestMetrics` registers `tcs.ingest.records{outcome=accepted|expired|dead_letter}`, `tcs.ingest.spans`, `tcs.ingest.attributes`, `tcs.ingest.key.mismatch`, `tcs.ingest.attributes.too.long` (counters), `tcs.ingest.batch.duration` (Timer), `tcs.ingest.batch.size` (DistributionSummary); `PartitionMaintainer` registers gauge `tcs.partitions.ahead` and `tcs.partitions.dropped{table=…}`.
- Post-commit semantics verified in code: `IngestService` touches no `MeterRegistry`; it returns `IngestResult` across the transactional proxy and only `OtlpRecordListener` records via `metrics.batchCommitted(...)` after the transactional call returns — a failed attempt records nothing (M-05 asserts +1 through a real 23514 failure+retry). At-least-once replay semantics pinned in `IngestMetrics` Javadoc, 03 §3.11 ("Deviation (Phase 4 review)") and M-03.
- `tcs.ingest.key.mismatch` rule (mismatch ⟺ record has spans and none's trace-id hex equals the key; null key with spans counts; record still accepted) implemented in `IngestService.keyMismatch` and tested.
- `tcs.partitions.ahead` is a live gauge over `coveredUntil()` vs the `Clock` bean, clamped to ≥ 0, returning 0 on `DataAccessException` (scrape never fails with the DB). All four states tested in full-context ITs against real PostgreSQL: future (exact seconds vs repository state), exhausted → 0, no partitions → 0 (coverage restored in `finally`), DB outage → 0 (`PostgresOutageIT`).
- `tcs.partitions.dropped{table}`: `countEndingBefore` (same-transaction, same-advisory-lock, immediately before `dropEndingBefore`; SQL `upper_bound <= :bound GROUP BY parent_table` matches the drop predicate) with counters incremented only after the drop transaction commits; lazily created per table from `tc.data_partition`; `PartitionMaintainerIT.given_parentLocked…` asserts no increment after the lock-timeout rollback.

## 4. Quality and conventions: CONFIRMED

- No `@MockitoBean`/`@SpyBean`, no `Thread.sleep` anywhere in tcs-v2 (grep); all waits bounded (Awaitility with deadlines; latches with timeouts); cleanup paths in `finally` (unpause, coverage restore) and clock-freeze instead of context dirties.
- Russian Javadoc/comments and Russian `@DisplayName` without test ids throughout the new classes; `given_when_then` names; constructor injection only (no field `@Autowired` found); `NamedParameterJdbcTemplate` with named parameters (incl. test-only `AsyncRoleProbe`); `KafkaDeadLetterPublisher` uses `List.of` headers and text-block-free simple concatenation consistent with conventions.
- Async paths run under the production role: `RoleSwitchingDataSource(target, defaultRole)` overload (plain ThreadLocal, no InheritableThreadLocal), ingester test datasource defaults to `tc_ingester`; asserted on real listener (`…-C-`) and scheduler (`scheduling-`) threads.
- Binding hardening: zero/negative and positive sub-millisecond `dead-letter-send-timeout`, `retry-max-interval` and `drop-lock-timeout` rejected (`IngesterProperties` + `IngesterPropertiesBindingTest`, 1 ms control cases green).
- Test-isolation measures are sound: per-test topics/groups (`otlp-traces-m0X`), starter self-tracing disabled in `application-it.yaml` (`tcs.tracing.enabled=false`), scheduled maintenance at 1 h in tests except M-07's own context.

## 5. Independent review closure: CONFIRMED

- All seven findings of `4-review.md` verified fixed in code: (1) Boot configurer + concurrency 8 + real-container assertion; (2) at-least-once semantics chosen by orchestrator, pinned in Javadoc/design/M-03; (3) gauge clamped and covered for all four states; (4) duration binding boundaries with tests; (5) startup order proven by phase-1 observer plus failure-aborts-startup child-context test at the real `DEFAULT_PHASE`; (6) default `tc_ingester` role with listener/scheduler thread assertions; (7) exact per-table dropped counters and no-increment-after-rollback.
- Both re-review findings of `4-rereview.md` verified fixed: the non-compliant plain `*Test` classes and `StubPartitionRepository` are gone (glob of the test tree confirms only `IdpGoldenRecordsTest` + `IngesterPropertiesBindingTest` remain as accepted plain tests), and the listener stand-in now uses `AbstractMessageListenerContainer.DEFAULT_PHASE`.
- Final independent verdict: APPROVE (`4-final-review.md`).

## 6. Gates: CONFIRMED

- Flake gate: `4-flake-gate.md` final candidate — 10/10 consecutive runs, each 14 M integration tests (5+1+1+1+3+1+2 across the seven M classes) + 6 accepted unit/golden/binding tests, zero failures, on the final diff after all corrections.
- Independent gate-run verification (this acceptance, 2026-12-03): `cd tcs-v2 && mvn verify` — **BUILD SUCCESS in 1:40 min, 327 tests, 0 failures/errors/skipped** (tc-domain 147; tc-test-infra 12; tc-persistence 35; starter 38; migrator 7; tc-ingester 49 = 43 IT + 6 unit; tc-query-api 39); `jacoco:check` "All coverage checks have been met" for tc-persistence, tc-ingester (line 97.4 %, branch 84.0 %) and tc-query-api; `spotless:check` clean in all 9 modules; all seven M-test classes executed and green. Matches the orchestrator's reported final verify exactly.
- No Phase 5 work: no controllers/OpenAPI/springdoc anywhere in tcs-v2 main code (only the pre-existing tc-test-infra test fixture `InfraTestApplication`); tc-query-api untouched by Phase 4 scope.

## 7. Docs and state: CONFIRMED (with post-acceptance obligations)

- Design is current with the implementation: 03 §3.10 shows the actual `@Scheduled` strings (initialDelay = maintenance interval), the SmartLifecycle phase-0 start-up run with the abort-on-failure contract, and the updated "Deviation (Phase 3, completed in Phase 4)" note; 03 §3.11 carries the at-least-once "Deviation (Phase 4 review)" note.
- `STATE.md` correctly does **not** mark Phase 4 accepted yet; plan §6 checkboxes and the §10.x Phase-4 results entry are not yet written. Per this brief's sequencing these follow the ACCEPT: orchestrator to tick plan §6 (4a-1, 4b-1, M-01…M-08, 4d-1, 4e-1), add the Phase-4 results section to plan §10, mark Phase 4 accepted in STATE, refresh the knowledge base, and only then commit — after one final full verify.

## Blockers

None.
