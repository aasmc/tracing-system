# Report 7-demo-c — Phase 7-0 red tests L-01…L-05

**Status:** RED — the two L-05 W3C propagation assertions expose a persistent production gap. No production fix was made, as required.

## What was added

- **Integration-test execution:** `opentelemetry-demo/pom.xml` now runs full-context `*IT` classes through the default Failsafe execution at `integration-test`/`verify`. Existing Surefire `*Tests` remain unchanged. Account and audit test POMs reuse the IdP test JAR and add only the required Spring test, OpenTelemetry SDK-testing and WireMock dependencies. The three-module boundary is unchanged.
- **L-01 — `idp-service/src/test/java/ru/aasmc/opentelemetrydemo/idp/IdpLoginIT.java` (5 tests):** complete three-step flow; exact string/long annotation values and searchable versus non-searchable keys; SHA-256 correlation; invalid password 401 after a normal typed result; invalid OTP 401 with retry; unknown/evicted-session 400; single-use code replay 400; 1,000-entry session/code-hash bounds; scans of all captured span values and logs for raw passwords, OTPs, codes and access tokens.
- **L-02 — `account-service/src/test/java/ru/aasmc/opentelemetrydemo/account/AccountServiceIT.java` (4 tests):** valid/invalid password and OTP against deterministic users; typed `verified` results; exact account-owned `user_id`, `client_id`, `idp.auth_session_id`, `auth.factor` and long `otp.attempt`; searchability; no credential leakage into spans or logs.
- **L-03 — `audit-service/src/test/java/ru/aasmc/opentelemetrydemo/audit/AuditServiceIT.java` (4 tests):** login/token events and exact annotations; immutable historical snapshots; 1,000-event bounded log with oldest-entry eviction; token correlation stores only SHA-256; raw code/token absence in spans and logs.
- **L-04 — three independent full-context tests:** `IdpTracingIT`, `AccountTracingIT` and `AuditTracingIT` each discover the actual starter-created `KafkaSpanExporter`, verify distinct default `spring.application.name`/ports 8082/8083/8084, and assert the SDK span resource's `service.name`. `RecordingKafkaExporter` then exports the captured span through the real starter exporter into Kafka `MockProducer`, checking topic, trace-ID key and non-empty OTLP payload without claiming broker E2E.
- **L-05 — real RestClient/WireMock tests:** `IdpDownstreamIT` (3 tests) checks IdP→account and IdP→audit `traceparent`, configured 150 ms timeout → 504, and account/audit errors → 502. `AccountDownstreamIT` (3 tests) independently checks account→audit `traceparent`, timeout → 504 and error → 502. Assertions parse W3C headers and require their trace IDs to equal the current server span's trace ID.
- **Test-only fixtures:** `AccountAuditStubs` now supports business rejection/status/delay stubs and chronological path/header capture; new `AuditStub`, `RecordingKafkaExporter` and `TracingProbe` support account/audit and exporter tests. All integration tests use constructor injection, Russian `@DisplayName`, bounded five-second Awaitility, real full contexts and WireMock only for downstream servers. No `MockitoBean`, field injection or plain unit substitute was introduced.

## Red reasons and green-on-entry

| Contract | First focused result | Final focused result | Red reason / disposition |
|---|---:|---:|---|
| L-01 `IdpLoginIT` | 5/5 passed | 5/5 passed | Green on entry; no production change. |
| L-02 `AccountServiceIT` | 4/4 passed | 4/4 passed | Green on entry; no production change. |
| L-03 `AuditServiceIT` | 4/4 passed | 4/4 passed | Green on entry; no production change. |
| L-04 IdP/account/audit | 3/3 passed across three focused runs | 3/3 passed | Green on entry; real bean/resource checks and MockProducer export passed. |
| L-05 IdP timeout/error tests | 2/2 passed | 2/2 passed | Green on entry. |
| L-05 account timeout/error tests | 2/2 passed | 2/2 passed | Green on entry. |
| L-05 `IdpDownstreamIT.traceparentBelongsToEachCurrentServerTrace` | Red | **Still red** | The first red was a fixture ordering error: WireMock returns serve events newest-first. The fixture was changed to chronological order without weakening assertions. The rerun then proved `traceparent` is actually `null` on the first IdP→account request. |
| L-05 `AccountDownstreamIT.auditReceivesCurrentAccountTrace` | Red | **Still red** | Green fixture behavior and successful audit response, but `traceparent` is `null` on the first account→audit request. This independently confirms the propagation gap on the second hop. |

**New integration-test total from focused runs:** **22 tests, 20 passed, 2 failed, 0 skipped**. Both persistent failures are L-05 missing-header behavior. L-01…L-04 and all four L-05 timeout/error tests are green. No assertion was weakened and no production source/resource file was changed to obtain these results.

Additional test-harness corrections were limited to removing a duplicate Failsafe execution ID, using `clean verify` for cross-module focused runs so stale reports cannot fail an unselected module, and simplifying recording-fixture cleanup after a non-failing `MockProducer is already closed` shutdown warning. These did not change production behavior or the propagation assertions.

## Requested verification

- `./mvnw spotless:apply` → success; **44 Java files** are formatted, including all eight new `*IT` classes.
- Final `./mvnw verify` → **BUILD FAILURE**, intentionally not hidden:
  - Existing Surefire tests: **3/3 passed**.
  - IdP Failsafe tests: **9 run, 8 passed, 1 failed, 0 skipped** — the failed test is the IdP L-05 propagation test.
  - Reactor summary: parent `SUCCESS`, `idp-service` `FAILURE`; `account-service` and `audit-service` `SKIPPED` after the IdP failure.
  - Account and audit final focused results remain those recorded above: account **7 run, 6 passed, 1 propagation failure**; audit **5/5 passed**.
- No live Kafka broker was used or claimed. The actual auto-configured producer can log an unreachable `localhost:9092` export failure when a test context closes; L-04 assertions instead use the deterministic MockProducer fixture. This is not a broker E2E result.
- No Compose, generator, README, KB, commit or Phase 7-1…7-6 work was performed. Concurrent root deployment files belonging to other packets were left untouched.

## Required follow-up

- An authorized production packet must make both instrumented `RestClient.Builder` call chains emit W3C `traceparent` with the current server trace ID. The exact internal instrumentation cause was not changed or presented as fixed here. After that production correction, rerun `IdpDownstreamIT`, `AccountDownstreamIT` and full `./mvnw verify`; the current red verify is the expected gate.
- Live Kafka/TCS ingestion/query, Compose, generator and L-06…L-12 remain later work. No live acceptance is claimed by this packet.
