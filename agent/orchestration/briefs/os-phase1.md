# Brief OS Phase 1 — client, test infrastructure and schema (MVP)

## Goal

Implement Tasks 1.1–1.3 of `agent/design-v2/11-opensearch-migration-plan.md` for the functional MVP. Use one real OpenSearch 3.10.1 node, one primary shard and zero replicas per index. No load tests, multi-node cluster, sharding benchmarks, HA drills or performance claims. Main application logic and idempotent schema behavior are the deliverables.

## Baseline and constraints

- Phase 0 is committed (`adf77a5`) and accepted. Reuse the approved `opensearch-java` 3.11.0, explicit `ApacheHttpClient5Transport`, Jackson 3 mapper and the documented `FAIL_ON_TRAILING_TOKENS` handling from `tc-opensearch/src/test/.../spike`.
- Latest stable dependencies at implementation time must be checked and pinned. Existing Boot 4.1.3 baseline stays. Do not use Spring Data OpenSearch repositories or starter auto-configuration; starter was proven to select deprecated RestClientTransport.
- Preserve `tc-persistence` ports/rows and existing JDBC behavior while adapters are migrated in later phases. No backend switch, dual write or PostgreSQL data migration. Existing tests must remain green.
- Follow `agent/orchestration/CONVENTIONS.md`, `CLAUDE.md`, Java 25 `-Werror`, constructor injection, Russian Javadoc/DisplayName and full-context `*IT` conventions. Keep changes scoped to Phase 1 files/tests.
- The interactive PostgreSQL demo is stopped. Test containers must be lightweight singleton/reuse containers with unique TCS labels; no heavy workload.

## Task 1.1 — module and explicit client configuration

1. Add `tc-opensearch` to the root reactor and dependency management; change its POM from standalone spike-only to a production library. Keep spike tests. Add production dependencies to `tc-ingester` and `tc-query-api` without replacing JDBC adapters yet.
2. Implement `OpenSearchProperties` and `OpenSearchClientConfiguration`. Use constructor-injected configuration properties, explicit bean registration and a closeable transport lifecycle. No Spring Data repositories.
3. Support URI list, credentials/external secret wiring, HTTPS trust material and hostname verification, connect/connection-request/socket response timeouts and bounded Apache pool settings. Do not hardcode credentials or trust all certificates. Provide an explicit test-only insecure mode rather than weakening production defaults; fail fast with useful errors for missing required URI/credentials/TLS material.
4. Build `ApacheHttpClient5Transport` with Jackson 3 `JsonMapper` configured exactly as required by client 3.11.0 (`FAIL_ON_TRAILING_TOKENS` disabled for supplied mapper). Keep Jackson 2 imports out of production code.
5. Add a small health check appropriate for the application and configuration tests covering valid real client calls, missing properties, TLS/hostname behavior and bounded settings. Import the client configuration explicitly into ingester/query contexts without replacing existing adapters. Ensure exactly one client/transport bean and no new DataSource/transaction manager is introduced by this configuration.

## Task 1.2 — singleton OpenSearch test infrastructure

1. Add the official Testcontainers OpenSearch module to `tc-test-infra` and `tc.image.opensearch=opensearchproject/opensearch:3.10.1` to the root POM/failsafe properties.
2. Extend `TcContainers` with a JVM-singleton `OpenSearchContainer`, unique `REUSE_LABEL`, one node, security disabled only in tests and bounded heap. Keep existing PostgreSQL/Kafka singletons unchanged.
3. Register the container in `TcContainersConfiguration`; supply the direct TCS OpenSearch properties through a `DynamicPropertyRegistrar` or explicit test configuration, not deprecated Spring Data starter auto-config.
4. Implement `OpenSearchProbe` for templates, indices, aliases, realtime get/count/search, PIT and tasks as needed by Phase 1. Avoid exposing payload logging. Add deterministic reset only for `tc-test-*` resources so classes are order-independent and repeated runs leave no prior indices. Do not touch PostgreSQL/Kafka reset logic.
5. Add focused test-infra ITs for startup, real version, reset and repeated use. Ensure parallel-safe unique prefixes or isolated fixture ownership; do not delete another test's resources.

## Task 1.3 — versioned schema and migrator

1. Add `tc-opensearch-migrator` as a Boot job with `OpenSearchMigratorApplication` and `application.yaml`. It must use the explicit client configuration and run provisioning on startup, exiting nonzero on failure. Add it to root modules/dependency management.
2. Implement `IndexNames` and `OpenSearchSchemaProvisioner` plus JSON templates under `opensearch/templates/`: span, attribute, important and control. Resource documents may share the ordinary template only if their exact mapping differs correctly; include every permanent index listed in plan §5.
3. Deterministic UTC bucket names round-trip `Instant ↔ lower/upper bound` with the existing 10-minute retention semantics. Test boundaries, DST-independent behavior and invalid names.
4. Templates must define `_source`, strict root mappings, `dynamic:false` for arbitrary OTLP JSON, `date_nanos` start/end, keyword fixed-width IDs, exact numeric fields, `schema_version`, content hash, nested operation members/correlations, settings, work/checkpoint/lease fields and important registry state. All indices use `number_of_shards=1`, `number_of_replicas=0`, `index.translog.durability=request` and an MVP-appropriate refresh interval. Auto-create is disabled.
5. Provisioner idempotently creates templates, permanent indices, aliases and current/future ordinary span/attribute/resource buckets. Add real stored scripts only if fully implemented/tested; otherwise leave their Task 6 implementation for later instead of placeholders. Existing compatible resources are reused; incompatible mapping/template/version fails loudly rather than silently mutating old indices.
6. Implement atomic alias add/remove, fixture cleanup and tests for repeat provisioning, template conflict, missing bucket, invalid concrete index, mapping strictness and cluster auto-create rejection. No production data migration or schema mutation of existing user data is performed; tests use only `tc-test-*`.
7. Run the migrator job twice against one real node and prove identical resulting templates/indices/aliases. Preserve version rule: future `vN` applies only to new indices and requires a separate plan.

## Documentation requirement from the user

- Explicitly document **all new production OpenSearch code**, especially infrastructure. Every class and public/package-visible API needs self-contained Russian Javadoc describing purpose, parameters, return values, exceptions and lifecycle as applicable. Record components and configuration properties need clear component semantics. Non-obvious private algorithms (template normalization, compatibility checks, bucket calculations, TLS/pool setup, alias reconciliation and reset) need local explanatory Javadoc/comments so the reader does not need an ADR or conversation to understand them.
- Add package-level documentation where it helps explain module boundaries. Document the reason for concrete time buckets and the distinction from sharding directly in `IndexNames`/provisioner. Document that Phase 1 provisioning only bootstraps current/next buckets while Phase 2 maintenance will manage retention.
- Do not repeat the code mechanically or add empty comments. Do not reference conversation turns, ADR numbers, plan task IDs or implementation history. No FQDN in code. JSON templates cannot carry comments, so the Java loader/provisioner must explain their common invariants and versioning policy.
- Documentation-only changes after implementation must preserve behavior and be covered by the same compile/verify checks.

## Verification and report

- Use TDD for each subsystem: failing focused test for the correct reason, implementation, then green. Keep individual functional datasets small.
- Run `mvn spotless:apply` on affected modules, then `mvn verify -pl tc-test-infra,tc-opensearch-migrator,tc-opensearch,tc-ingester,tc-query-api -am` from `tcs-v2`. This must include existing JDBC tests and the three Phase 0 spike tests in the reactor.
- Run `mvn verify -pl tc-test-infra -am` again to prove repeatability. No load benchmark.
- Check dependency tree for the exact client/Jackson stack, `git diff --check`, and remove only test-created resources. Do not commit, mark plan checkboxes or update STATE/README/KB.
- Write `agent/orchestration/reports/os-phase1.md`: DONE/BLOCKED, files, TDD evidence, exact tests/results, two-run provisioning proof, deviations and remaining adapter work, under ~100 lines.

Return DONE/BLOCKED, changed files, verification results and blockers.
