# Independent review — OpenSearch Phase 7 MVP (Tasks 7.1–7.2)

**Verdict: APPROVE**  
**Risk: LOW**

The Phase 7 implementation satisfies the single-node deployment and functional-acceptance MVP contract. No critical, major or minor findings were found in the reviewed diff from `f7fcd25`, deployment/demo configuration, production runtime changes or `opentelemetry-demo/ui-e2e/journey.spec.ts`.

## Findings

No open findings.

## Reviewed evidence

### Single-node deployment, health and security claims

- `docker-compose.yml:9-32` defines one bounded `opensearchproject/opensearch:3.10.1` container with a dedicated volume, healthcheck and no public port. `deploy/opensearch/opensearch.yml:1-9` configures single-node discovery and clearly limits disabled security to the isolated demo.
- The migrator uses the existing JVM build pattern and `service_completed_successfully` gates ingester/query startup (`docker-compose.yml:92-115`, `:147-153`, `:193-197`). Provisioning is repeatable and uses explicit URI/insecure-demo settings; no production secret or trust-all configuration was introduced.
- `deploy/opensearch/security/roles.yml:1-28` is only a documented future least-privilege example and is not mounted or presented as production TLS/RBAC. Existing templates retain one primary shard and zero replicas.
- Base Compose has no PostgreSQL/old migrator dependency. Isolated runners create unique projects and clean only their own resources; the implementation does not read, migrate or delete legacy PostgreSQL volumes.

### Production runtime without PostgreSQL/DataSource

- `IngesterApplication.java:10-13`, `QueryApiApplication.java:13-20` and `OpenSearchMigratorApplication.java:18-27` exclude `DataSourceAutoConfiguration`. No `SPRING_DATASOURCE_*` variables are required by the deployment.
- Production work/projection/settings/retention adapters are OpenSearch. `QueryTransactions.java:6-17` no longer opens JDBC transactions; `ImportantTraceMaintenance.java:69-93` uses the shared OpenSearch lease/fencing mechanism.
- Legacy JDBC classes remain only in legacy/test paths. `PartitionMaintainer` has no production stereotype registration, and `QueryFallbackDataSourceConfiguration` is not a configuration component; it is imported only by its explicit JDBC contract test.
- Bucket duration is propagated consistently through provisioning, writer, resource reads and ordinary maintenance (`IndexNames.java:60-72`, `OpenSearchSpanBatchWriter.java:239-247`, `OpenSearchTraceReader.java:168-174`). The default remains ten minutes and shortened retention uses one minute.

### Live verifier, recovery and retention

- `live_smoke.py` uses OpenSearch count/search/scroll APIs and Kafka tooling, not SQL. `read_all_documents` clears its scroll, and textual secret scans cover all nested values as well as tokenized logs.
- DLQ checks preserve original key/value and reason/source metadata and verify the metric (`live_smoke.py:382-423`). OpenSearch pause produces lag and unavailable operation evidence; unpause recovers exactly three traces with no duplicate logical span identities (`:425-462`).
- `analytics_demo.py:59-119` compares API counts with independent OpenSearch operation/distinct-trace counts and verifies successful/error important filters. No approximate substitute was introduced.
- `retention_drill.py:318-434` checks ordinary expiry against the real shortened window, exact counts, fresh-row survival, lag and actual index deletion. `important_retention.py:74-164` verifies ordinary 404 → important 200/partial → important 404 plus registry/span/attribute/resource cleanup.

### Readiness and browser operation timeline

- `verifier.py:279-366` requires one matching operation in both detail and important-operation list, exactly three traces, `important=true`, `partial=false`, zero errors/truncation, `availableTraceCount=3`, expiry and nonempty matched rules with IDs/names. Expected services/roots and exact session linking are checked with a bounded timeout. This is stronger than the former nonzero-stats readiness check.
- `test_live_evidence.py` validates metadata requirements and bounded behavior without making an actual wait unbounded.
- `opentelemetry-demo/ui-e2e/journey.spec.ts:34-53` opens the real operation, requires three timeline bars and follows each trace link before checking the deep-linked span. It uses actual Keycloak login, not an MSW substitute.
- `analytics-journey.spec.ts:121-129` independently verifies the important operation timeline, while `retention-journey.spec.ts` verifies survived/partial and expired UI states.

### Scope and documentation

- `check-acceptance.sh` contains bounded functional checks and an isolated final interactive project; no benchmark, HA/node-loss or snapshot-restore step was added.
- Acceptance documentation explicitly defers multi-node/HA, production sizing, heavy load/profile-M and restore drills. No hidden production-HA or restore claim was found.
- New non-obvious production/configuration code has Russian documentation. No new inline FQDN was found in the reviewed Phase 7 production changes.

## Independent lightweight verification

Executed without live load or a full reactor rerun:

- `python3 -B deploy/demo/verify/test_compose_contract.py` — **11/11 PASS**.
- `python3 -B deploy/demo/verify/test_a9_contract.py` — **4/4 PASS**.
- `python3 -B deploy/demo/verify/test_live_evidence.py` — **10/10 PASS**, including exact important metadata and bounded waits.
- `bash -n` for start-demo, acceptance and all live/analytics/retention runners — **PASS**.
- Base, analytics and important-retention `docker compose ... config --quiet` — **PASS**.
- `mvn -pl tc-opensearch -am -Dtest=IndexNamesTest -Dsurefire.failIfNoSpecifiedTests=false test` — **BUILD SUCCESS**, **9/9 tests**.
- `git diff --check f7fcd25 --` — clean.

The acceptance report's full 647-test run and live/browser runs were reviewed as supplied evidence but were not independently rerun. No source code, plan or STATE was modified, no load test was run, and no commit was created; only this review report was written.
