# Brief 7-demo-ab — Phase 7-0 steps a+b: three business services and test model

## Goal

Implement the API/module/test-model foundation of the approved plan §9 item 7-0 in the independent nested `opentelemetry-demo` repository. Exactly three executable business applications; no L-test packet or Compose production implementation yet. Do not touch tc-ui or root Phase 6 code.

## Scope

1. Convert `opentelemetry-demo` to a parent POM with exactly `idp-service`, `account-service`, `audit-service`. Move/reuse the existing IdP scenario; no fourth executable application remains. Each module directly uses `ru.aasmc:otlp-kafka-export-tracing-starter:0.1.0-SNAPSHOT`; document/build with the required TCS parent POM.
2. **idp-service API:** existing first-factor/second-factor/token endpoints, bounded in-memory session/single-use hashed authorization-code state, typed service results and downstream clients. Controllers return business failures after annotated methods return normally so failure traces keep attributes.
3. **account-service API:** synthetic user/password/OTP verification contracts; **audit-service API:** bounded security-event log and token/event audit contract. Internal DTOs contain no raw passwords/OTPs/codes/tokens in trace attributes or logs.
4. **Call graph:** T1 idp→account→audit, T2 idp→account→audit, T3 idp→audit. Define validated base-url/connect/read-timeout properties and RestClient.Builder-based downstream API structure; full propagation assertions are L-05 in the next packet.
5. **Correlation/annotations:** reuse `idp.auth_session_id` (T1/T2), SHA-256 `oauth.authorization_code` (T2/T3), searchable `user_id`, `client_id`, `auth.factor`; non-searchable `otp.attempt`; optional audit event type. Wire actual `@TraceAttribute`/`@TraceAttributes` methods for these values without secret leakage.
6. **Test model:** deterministic synthetic users/workflow builder, existing in-memory span capture, WireMock account/audit stubs with traceparent capture, fake HTTP transport hooks for generator tests, reusable live-token/Compose helpers if they belong to test code. Convert existing tests to constructor injection/Russian comments and DisplayName; no new L-tests yet.

## Rules/verification

- Java/Spring conventions, -Werror/Spotless/JaCoCo, no Optional parameters/fields, no field injection. Keep services independently executable with distinct service.name.
- Do not add Compose/images/generator implementation/README in this packet; do not commit either repository, edit KB or start existing 7-1…7-6.
- Run demo `mvn verify` and existing tests, install required starter+parent first if needed. Record module/test counts and unresolved live dependencies.
- Write `agent/orchestration/reports/7-demo-ab.md` in the root repository and return verbatim.
