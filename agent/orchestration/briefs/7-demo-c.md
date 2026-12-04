# Brief 7-demo-c — Phase 7-0 red tests L-01…L-05

## Goal

Add the real full-context Java integration tests against the completed three-service APIs. Record red reasons and green-on-entry; no production fixes in this packet.

- **L-01 idp-service:** complete three-step flow, invalid password/OTP/expired session/replayed code and downstream statuses, bounded state, hashed/single-use code, exact typed annotation values/searchability and no secrets in spans/logs.
- **L-02 account-service:** valid/invalid password and OTP, typed normal results, own annotations, deterministic users and no credential leakage.
- **L-03 audit-service:** login/token events, immutable snapshot/bounded state, exact annotations and no raw code/token leakage.
- **L-04 every module:** real `KafkaSpanExporter` bean discovery through the actual starter and correct `service.name`/default separation. Use a recording Kafka producer/test fixture rather than claiming a broker E2E here.
- **L-05 propagation/errors:** real RestClient calls to WireMock account/audit prove W3C `traceparent` belongs to the expected current trace on each hop; delayed downstream → configured 504, error/unavailable → correct 502/typed result; no uninstrumented `RestClient` construction.

## Rules

- Full-context `*IT`, constructor injection, Russian comments/DisplayName, bounded Awaitility, real starter/RestClient, WireMock only for downstream servers. No MockitoBean/field injection/plain unit classes outside accepted conventions.
- Preserve the three-module boundary and all existing green executable smoke behaviour. No Compose/generator/README/KB/commit/Phase 7-1…7-6.
- Run each new test red where behaviour is missing and record green-on-entry honestly. Do not weaken assertions or implement production fixes.

## Report

Run focused tests and demo `./mvnw verify`; write root `agent/orchestration/reports/7-demo-c.md` with exact counts/red reasons and remaining live work. Return verbatim.
