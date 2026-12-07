# Independent re-review — OS-0.2 OpenSearch compatibility spikes

**Verdict: APPROVE**  
**Risk: LOW**

The previous latest-stable finding is closed. No new dependency, JSON, compatibility, lifecycle, or starter-transport issues were found.

## Previous finding — resolved

**Location:** `tcs-v2/tc-opensearch/pom.xml:15-35`, `:44-55`, `:74-96`; `agent/orchestration/reports/opensearch-compatibility-spike.md:18-39`, `:48-53`, `:80`.

- `spring-data-opensearch-starter` is now **3.1.5**, the latest stable release in the permitted Boot-4.1 line. Its published POM explicitly targets Boot **4.1.3** and `opensearch-rest-client:3.10.0`; the prohibited 3.2.x/Boot-4.2 line was not selected.
- Test-only JUnit is aligned to **6.1.3** through a local JUnit BOM. Maven Central's newer `6.2.0-M1` is a milestone, not a stable release, so 6.1.3 is the correct latest-stable choice.
- Test-only Jackson core and databind are aligned explicitly to **3.3.0**, the current stable release. Boot remains **4.1.3**, and all dependency declarations remain test-scoped in the standalone spike.
- Server **3.10.1** and client **3.11.0** remain pinned. The implementation report now contains the current starter/rest-client, JUnit, and Jackson versions and two full green runs with those exact pins.

## Compatibility and dependency verification

The independently executed `mvn -f tc-opensearch/pom.xml dependency:tree -Dscope=test` confirms:

- `opensearch-java:3.11.0` with Apache HttpClient 5 and the confined Jackson 2.21.8 baseline dependencies;
- `spring-data-opensearch-starter:3.1.5`, Boot 4.1.3, and `opensearch-rest-client:3.10.0`;
- JUnit API/params/engine/platform uniformly at 6.1.3;
- Jackson core/databind uniformly at 3.3.0, with the expected `jackson-annotations:2.21` dependency;
- no JSON exclusions or artifact substitutions. The only exclusion remains `opensearch-rest-high-level-client`.

The Jackson 3 supplied-mapper/`FAIL_ON_TRAILING_TOKENS` checks and real source round-trip remain in place and pass with 3.3.0. The official client compatibility caveat is unchanged and accurately reported: JDK 25 is still not listed upstream; green runtime evidence is not represented as official support.

## Starter NO-GO remains valid

`OpenSearchStarterIT` still proves real Boot 4.1.3 auto-configuration and real CRUD while the sole transport is deprecated `RestClientTransport`, not `ApacheHttpClient5Transport`. Jackson 3 application/Jsonp mappers remain intact, and the Elasticsearch auto-configuration exclusions are explicit. Thus the recommendation is still correctly **NO-GO for starter-only auto-configuration**, with GO only for the independently tested explicit Apache transport configuration. No workaround is hidden by the version updates.

## Independent full verification

Executed with the actual current POM:

```text
mvn -f tc-opensearch/pom.xml verify
```

Result: **BUILD SUCCESS**, 37.562 s; **11/11 tests**, zero failures/errors/skips (`OpenSearchCompatibilityIT` 9, `CompositeCursorIT` 1, `OpenSearchStarterIT` 1), Spotless green. This independently supplements the implementer's two full green runs. No spike OpenSearch/Ryuk containers or `tcs-os02` networks remained afterward. `git diff --check` passes, and no production/root-reactor changes were introduced.
