# Independent re-review — OpenSearch Phase 1 MVP

**Verdict: APPROVE**  
**Risk: LOW**

All findings from the previous review are resolved. No new backend-selection, dependency, schema, lifecycle, or fixture-isolation problems were found in the actual diff.

## Resolution of previous findings

### JDBC startup and conditional semantics — resolved

**Location:** `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/OpenSearchClientConfiguration.java:38-51`; `OpenSearchClientConfigurationTest.java:15-37`; `OpenSearchTestContextInitializer.java:8-38`.

`@ConditionalOnProperty(tcs.opensearch.uris)` suppresses only `OpenSearchClient`, transport and health indicator when no URI is configured. It does not select JDBC/OpenSearch adapters or introduce a backend switch. Existing JDBC beans and application configuration are untouched.

The no-URI test proves successful startup without a server and with no client/transport/health beans. A second test proves that explicitly setting URI without production credentials still fails validation. TLS/credential rules, explicit `ApacheHttpClient5Transport`, Jackson 3 and `FAIL_ON_TRAILING_TOKENS` handling remain unchanged. Test-only properties are supplied early enough for conditional evaluation by `OpenSearchTestContextInitializer` rather than being applied too late by a bean registrar.

### Important registry fencing — resolved

**Location:** `tcs-v2/tc-opensearch/src/main/resources/opensearch/templates/important-registry-v1.json:24-37`; `OpenSearchSchemaProvisionerIT.java:110-123`.

`deletion_fencing_token` is mapped as `long` alongside `state`, `deleting_since` and `expires_at`. A dedicated real-schema test asserts the field types, so the required CAS cleanup state is no longer omitted.

### Scoped reset and parallel isolation — resolved

**Location:** `tcs-v2/tc-test-infra/src/main/java/ru/aasmc/tracing/testinfra/OpenSearchProbe.java:26-73`; `OpenSearchContainersIT.java:96-125`; `OpenSearchSchemaProvisionerIT.java:30`; `OpenSearchMigratorApplicationIT.java:37`, `:179-188`.

Reset now requires a concrete owner matching `tc-test-<owner>`, rejects wildcard input, deletes only `<owner>-*` indices and that owner's templates, and no longer changes global cluster settings. Schema and migrator use distinct `tc-test-schema` / `tc-test-migrator` prefixes with matching scoped cleanup.

The parallel test creates two owners concurrently, resets one and proves the other's index, template and alias survive. The non-owner `infra-probe-keep` check is also retained. This addresses the actual destructive interaction rather than merely renaming fixtures.

### Jackson dependency hygiene — resolved

**Location:** `tcs-v2/pom.xml:53`, `:107-114`.

`tools.jackson:jackson-bom:3.3.0` is imported centrally. Independent compile dependency-tree checks now select Jackson core/databind **3.3.0** in `tc-opensearch`, `tc-test-infra`, `tc-ingester`, and `tc-query-api`. The client's Jackson 2 baseline runtime remains present without exclusions; no Spring Data repositories or production starter auto-configuration was introduced.

### FQDN and documentation — resolved

The previously identified inline fully qualified references were replaced with imports. No remaining instances were found in the new code. New conditional lifecycle behavior and reset ownership have self-contained Russian Javadoc. Bucket-vs-sharding and Phase 2 retention responsibilities remain correctly documented.

### Migrator lifecycle — resolved

**Location:** `tcs-v2/tc-opensearch-migrator/src/main/java/ru/aasmc/tracing/collector/opensearch/migrator/OpenSearchMigratorApplication.java:30-46`; `OpenSearchMigratorApplicationIT.java:113-148`.

Provisioning runs in try-with-resources after context creation. The failure test preserves the original template-conflict exception and verifies both inactive context and `Connection pool shut down` on subsequent transport use. Successful double provisioning still produces identical resources.

## Independent verification

- `mvn -pl tc-opensearch,tc-ingester,tc-query-api -am dependency:tree -Dscope=compile` — **SUCCESS**, confirmed the versions above.
- `mvn verify -pl tc-opensearch-migrator,tc-test-infra -am` — **BUILD SUCCESS**, 1:25. Across Surefire/Failsafe XML: **48 tests, 0 failures, 0 errors, 0 skipped**, including conditional startup, scoped parallel reset, schema/fencing and migrator failure lifecycle tests.
- `git diff --check adf77a5 --` — clean.
- No load tests were run. No code, plan or STATE was modified and no commit was created.
