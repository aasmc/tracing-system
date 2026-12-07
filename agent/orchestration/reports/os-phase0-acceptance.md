# OpenSearch MVP Phase 0 acceptance — ACCEPT

**Verdict: ACCEPT for the user-defined functional MVP scope.** Phase 1 may proceed. No load tests or new containers were run during this acceptance.

## Verified evidence

- Task 0.1 has independent **APPROVE** in `os-0-1-contract-review.md`: versioned PostgreSQL golden fixture, all 21 public API operations, exact JSON/storage contracts and isolation fixes. Reported full result: **372 tests, 0 failures/errors/skips**. Acceptance spot-check of the preserved XML confirmed 24/24 targeted tests.
- Task 0.2 has independent **APPROVE** in `os-0-2-spike-review.md`: OpenSearch server 3.10.1, latest `opensearch-java` 3.11.0, Java 25, multi-release Jackson 3 mapper, CRUD/Bulk/CAS/routing/composite/PIT/partial-shard/source fidelity and dependency checks. Reported result: **11 tests, 0 failures/errors/skips**; acceptance spot-check confirmed 11/11.
- `spring-data-opensearch-starter` 3.1.5 was evaluated but not selected: its auto-configured transport is deprecated `RestClientTransport`. The approved design is explicit `ApacheHttpClient5Transport` with Jackson 3.

## MVP boundaries accepted from the user

- One OpenSearch instance, one primary shard and zero replicas per index; `wait_for_active_shards=1`.
- Application logic and functional demo checks are the goal. Heavy benchmarks, two-hour runs, sharding, node-loss drills and production-HA/capacity gates are explicitly excluded.
- Task 0.3 and its experimental harness are not part of the MVP. No performance or production-capacity claim is made.

## Remaining limitations

- The official client compatibility matrix does not list JDK 25; actual Java 25 spike checks passed, but this is not an upstream support claim.
- Throughput, HA, production NFR and final production topology remain unverified by design.
