# Brief 7-live — Phase 7-0 live Compose verifier and real UI E2E

## Prerequisites

Phase 6 accepted; demo a+b, infrastructure L-07 and generator L-06 are complete. L-01…L-05 may run concurrently as a test-only packet: do not edit its Java test files. Rebase onto actual files/contracts. No MSW, TestJwtIssuer, MockMvc or component fakes are allowed as live proof.

## Required implementation/checks

1. `deploy/demo/verify/`: stdlib Python live verifier + shell orchestration with bounded polling and cleanup traps. `opentelemetry-demo/ui-e2e/`: pinned Playwright real-browser configuration and journey using real Keycloak/UI/API. Any Compose fix must preserve L-07.
2. Cold start from `down -v --remove-orphans`; build/start all images; every long-running service healthy and every bootstrap/migrator job exits 0. Record image/container health and startup evidence.
3. **L-08:** execute a known full business workflow and query `idp.login` by session; exactly three traces with expected service names, timeline/linking values, hashed code and searchable/non-indexed attributes. API token obtained from real Keycloak.
4. **L-09:** real Chromium journey: Keycloak login as demo, attribute search, three operation bars, open T1/T2/T3, deep-linked span drawer, `otp.attempt` visible in details but absent from indexed keys; no browser/JS errors. Also noaccess 403 and missing/invalid token 401 API paths.
5. **L-10:** produce unique invalid protobuf bytes to `otlp-traces`; assert real DLQ original key/value + UNDECODABLE/source headers, dead_letter metric increase, then another full login succeeds.
6. **L-11:** pause PostgreSQL from host (never mount Docker socket); prove consumer lag/no new visible operation; always unpause via trap; recovery gives exactly three traces and no duplicate span identities/offset loss.
7. **L-12:** CORS positive/negative, secret scan of logs/attributes, five-minute finite business-load run with bounded lag returning to baseline and no OOM/restart. Explicitly not a profile-M benchmark.
8. Write machine-readable and human-readable smoke evidence outside git/ignored; remove only resources created by verification. Run the complete clean live smoke three consecutive times without flakes; any code change invalidates prior runs.

## Report

Write `agent/orchestration/reports/7-live.md` with exact commands, per-L evidence, startup/health, three run hashes/results and unresolved limits. Return verbatim. No independent-review self-approval, README/KB/commit or existing 7-1…7-6 implementation.
