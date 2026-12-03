# Brief 4-review-fix-2 — close Phase 4 re-review findings

## Required changes

1. Remove `PartitionMaintainerAheadTest`, `StartupPartitionMaintenanceTest` and their dedicated `StubPartitionRepository`. Do not create replacement plain `*Test` classes outside tc-domain.
2. Move all four gauge states into existing full-context `*IT` coverage using real production beans/Testcontainers: future coverage, exhausted coverage (0), no partitions (0), DB unavailable (0 without scrape failure). `PartitionMaintainerIT` and `PostgresOutageIT` are natural homes; preserve suite isolation and always resume PostgreSQL.
3. Move startup-failure coverage into full-context `StartupIT`. Use the real `StartupPartitionMaintenance` and a failing maintenance test double/configuration launched in a child Spring Boot application context if the main test context must remain healthy. Prove that a later-phase listener stand-in at the real Kafka container phase (or the real listener container) never starts after maintenance throws. No same-phase stand-in and no plain `AnnotationConfigApplicationContext` test class.
4. Preserve the existing `StartupOrderObserver` normal-start proof and all production corrections. No production behaviour changes are expected.
5. Russian comments/DisplayName, named JDBC, bounded waits and complete child-context cleanup. No MockitoBean, no new accepted convention exceptions.

## Verification/report

- Focused `StartupIT`, gauge/outage ITs, `mvn spotless:apply`, full `cd tcs-v2 && mvn verify`.
- Write `agent/orchestration/reports/4-review-fix-2.md` with exact test totals and evidence of real Kafka phase/failure ordering. Return verbatim.
- Do not run the 10-times gate, commit, edit the knowledge base or start Phase 5. The orchestrator will rerun the gate on this final diff.
