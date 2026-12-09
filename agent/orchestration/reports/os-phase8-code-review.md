# Independent final re-review — OpenSearch Task 8.1 MVP

**Verdict: APPROVE**  
**Risk: LOW**

The remaining CI cleanup finding is fixed. The legacy JDBC/PostgreSQL removal is complete in application code, Maven dependencies, runtime, deployment and test infrastructure. No open findings or functional regressions were found.

## Findings

No open critical, major or minor findings.

## Resolution of the previous finding

**Location:** `.github/workflows/trace-collector.yml:22-25`.

The workflow now pre-pulls `opensearchproject/opensearch:3.10.1` instead of `postgres:18.7`, while retaining the existing Kafka image pre-pull. This matches the current integration-test infrastructure and removes the last legacy PostgreSQL reference identified by the review. No additional verification beyond inspecting the actual workflow was necessary.

## Reviewed evidence

### Removal is complete in code and dependencies

- `tc-schema-changelog` and `tc-schema-migrator` are absent from both the reactor and filesystem; `tc-opensearch-migrator` remains.
- JDBC adapters, `PartitionRepository`, fallback DataSource classes, transaction helpers, SQLSTATE handling, JDBC probes/roles and Liquibase migrations are deleted. Domain ports, rows, routing adapters, OpenSearch implementations and testmodel builders remain.
- Maven POMs no longer declare PostgreSQL, Spring JDBC, Liquibase or PostgreSQL Testcontainers. An independently generated full `mvn dependency:tree` contains no `org.postgresql`, `spring-jdbc`, `spring-boot-jdbc`, Liquibase, `javax.sql`, `DataSource`, `JdbcTemplate`, `NamedParameterJdbcTemplate` or `testcontainers-postgresql`, including test scope.
- `spring-tx` remains only for data-access exception contracts and does not create a transaction manager or DataSource. `TcContainers`/`TcContainersConfiguration` start only Kafka and OpenSearch.

### No coverage gap after deleted JDBC tests

- Settings, projection, queue, lease and analytics have dedicated OpenSearch ITs covering CAS, merges/tombstones, versions, criteria and exact groups.
- Important readers/writers, retention, partial members and operation projection are covered by OpenSearch ITs and shared projector/business-operation/controller tests.
- `OpenSearchResourceFanOutIT` directly covers bucket/resource freshness, replay and duplicate prevention, so deleting the old transaction-based resource-cache test does not remove its production coverage.
- DLQ metadata and Kafka offset recovery are covered by `OpenSearchWriteFailureIT`, ingester fixtures and live pause/recovery checks. `StorageContractIT` preserves golden REST, criteria order, timestamps and retention semantics. `IdpLoginE2EIT` preserves the real three-service/three-trace workflow without SQL.

### Deployment and scope

- Compose contains no PostgreSQL/old migrator services or volumes. Isolated runners use new OpenSearch projects and do not read/delete external PostgreSQL volumes.
- No data migration or dual write was found. Production and test classpaths are OpenSearch-only for persistence.
- New/changed production comments document behavior in Russian. No new inline FQDN was found. Historical SQLSTATE mentions in retained port Javadoc are documentation-only and do not create JDBC dependencies.

## Independent verification

All checks were static or small focused scenarios; no heavy load was run.

- Actual CI workflow inspection — OpenSearch and Kafka images only, no PostgreSQL pre-pull.
- `mvn dependency:tree` — **BUILD SUCCESS**, no forbidden JDBC/PostgreSQL entries.
- `mvn -pl tc-opensearch -am -Dtest=OpenSearchDependencyArchitectureTest,DomainArchitectureTest test` — **5/5 tests**.
- OpenSearch settings/projection/work/lease/analytics — **19/19 tests**.
- Golden `StorageContractIT` — **5/5 tests**.
- `OpenSearchResourceFanOutIT` — **2/2 tests**.
- `opentelemetry-demo/mvnw -f pom.xml verify` — **BUILD SUCCESS**, **12/12 tests**, including the real IdP → Kafka → ingester → OpenSearch → Query API workflow.
- Python contracts — **11/11**, **4/4**, **10/10**.
- `git diff --check 2ebd739 --` — clean.

The implementer-reported full 513-test TCS reactor run was not independently rerun. No source code, plan, STATE, README, design docs or KB was modified, no load test was run, and no commit was created; only this review report was updated.


## Independent UI duration fix review — final re-review

**Verdict: APPROVE**  
**Risk: LOW**

This verdict applies only to the post-Task 8.1 UI duration fix; the Task 8.1 verdict above remains unchanged. The empty/zero-duration finding is closed, with no open findings in the reviewed fix.

### Resolved MINOR — empty and zero-duration traces

**Location:** `tcs-v2/tc-ui/src/components/Waterfall.tsx:76-86,204,219-221`; regression: `tcs-v2/tc-ui/src/test/unit/u03-waterfall.test.tsx:56-69`.

The previous `1.0 мс` empty-trace result is fixed:

- Non-finite intervals are filtered before the minimum/maximum calculation.
- When no valid intervals remain, timing falls back to `{ start: 0, width: 0 }`.
- Valid intervals use `Math.max(end - start, 0)`, so spans with the same start and zero duration produce a zero-width trace.
- The duration label formats this value as **`0 нс — общая длительность трейса`**.
- Bar geometry uses `Math.max(timing.width, 1)` as its denominator, preventing division by zero and `NaN` for the covered empty/zero-duration cases.

The regression exercises both an empty span list and multiple zero-duration spans with an identical start, including an explicit absence-of-`NaN` assertion.

### Independent verification

- Focused tests passed: `npm --prefix tcs-v2/tc-ui test -- src/test/unit/u03-waterfall.test.tsx src/test/unit/u05-operations.test.tsx` — **2 files, 13/13 tests** (`u03`: 9/9, `u05`: 4/4).
- The previously reviewed Intl/locale configuration and `formatNanos` non-numeric fallback remain correct.

The implementer-reported full UI **74/74** run and typecheck/build **PASS** were not independently rerun. No code, plan, STATE, README, design docs or KB was modified; no load test was run and no commit was created. Only this review report was updated.
