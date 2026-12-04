# Phase 7-0 acceptance gate — live demo (acceptor, 2026-12-04)

**Verdict: ACCEPT.**

Scope: brief `briefs/7-acceptance.md`; reports `7-demo-ab.md`, `7-demo-c.md`, `7-propagation.md`, `7-load.md`, `7-infra.md`, `7-live.md`, `7-live-review.md`, `7-review-fix.md`, `7-java-review-fix.md`, `7-rereview.md`, `7-live-final.md`, `7-live-complete.md`, `7-readme.md`, `7-final-review.md`. Nothing was taken on trust: this gate independently re-ran every build/test gate (TCS reactor, demo reactor, Python suites, UI gates incl. Lighthouse) and independently audited the recorded live evidence (recomputed all evidence and `run.json` hashes, re-derived the fingerprint unions, re-computed the current source-tree provenance, inspected raw per-check evidence, verified Docker cleanup).

## 1. Three business services with real starter, propagation, correlation, no secrets: CONFIRMED

- `opentelemetry-demo` is a parent POM with exactly three independently executable services — `idp-service` (8082), `account-service` (8083), `audit-service` (8084) — each directly depending on `ru.aasmc:otlp-kafka-export-tracing-starter:0.1.0-SNAPSHOT` and packaging a Boot executable jar (independently re-verified: `./mvnw verify` BUILD SUCCESS, all three jars repackaged).
- Real call graph over instrumented `RestClient`: first factor IdP→account→audit, second factor IdP→account→audit, token IdP→audit. W3C propagation verified in code: all three application classes declare an explicit `W3CTraceContextPropagator` bean (the diagnosed Boot no-op-propagator gap), and the unchanged L-05 `traceparent` assertions are green in the independent demo run.
- Typed annotations verified in code (`IdpLoginService`): searchable `user_id`, `client_id`, `auth.factor`, `idp.auth_session_id`, SHA-256-hashed `oauth.authorization_code`; `otp.attempt` explicitly `searchable = false`. Only code hashes are stored (`IdpLoginState`); raw passwords/OTPs/codes/tokens never appear as annotation or log values — enforced by L-01…L-03 span/log scans and by the live secret scans (item 5).
- Review corrections verified in code: per-session monitor with identity re-check makes second factor atomic (`IdpLoginState.SessionState.monitor`, `IdpLoginService.secondFactor`), and `consumeAuthorizationCode(codeHash, clientId)` binds codes to the issuing client without consuming on mismatch; both pinned by `IdpReviewIT` (barrier-controlled concurrency, mismatched-client redemption), green 2/2 in the independent run.

## 2. Compose infrastructure: CONFIRMED

`docker-compose.yml` read in full: 14 services — PostgreSQL 18.7 with least-privilege `tc_owner`/`tc_migrator`/`tc_ingester`/`tc_query` bootstrap (`deploy/postgres/init-tcs.sh`, passwords as psql variables), Kafka 4.2.2 with auto-create off + idempotent topic init (`otlp-traces`/`otlp-traces.dlq`, 3 partitions, RF=1, retention), migrator (exit-0 gate, first partitions), ingester (concurrency 3, prometheus), query-api (internal JWKS + public issuer + `tcs-api` audience), Keycloak 26.4.7 with realm import + role-gated `tcs.read` scope init (`demo` gets `tcs-reader`, `noaccess` does not), exactly three `demo.role=business` services, real `tc-ui`, real `load-generator`, profile-gated `verifier`. Only four loopback publications (`127.0.0.1`: 8080 UI, 8081 query, 8082 IdP, 9080 Keycloak); `backend` network `internal: true`; every service `no-new-privileges` with CPU/memory limits and bounded JVM/pools; health/dependency ordering (migrator/kafka-init/keycloak-init `service_completed_successfully` gates); **no Docker socket mount anywhere**. Live startup evidence (audited): all 10 long-running services healthy, `kafka-init`/`migrator`/`keycloak-init` exit 0 in every run.

## 3. L-01…L-07 and propagation: CONFIRMED (independently re-run)

- Demo reactor: **27/27 tests, 0 failures/errors/skips** — surefire 3 + IdpService failsafe 11 (L-01 ×5, L-04 ×1, L-05 ×3, review regressions ×2) + Account 8 (L-02 ×4, L-04 ×1, L-05 ×3) + Audit 5 (L-03 ×4, L-04 ×1). The L-05 red history (propagation gap → `W3CTraceContextPropagator` fix) and both review reds (double code issuance [200,200]; mismatched-client 200) are documented with red-first evidence and are green now without weakened assertions.
- L-06 load generator: **17/17 OK** (incl. the fingerprint-summary test and the bounded loopback HTTP smoke). L-07 Compose contract: **10/10 OK** within the verify suite (**14/14 OK** total incl. the secret/provenance evidence tests). Shell syntax, realm JSON and `git diff --check` (root + nested) all clean.

## 4. L-08/L-09 live API and real UI: CONFIRMED (evidence audited)

Audited `run.json` + raw files in all three runs of `/tmp/tcs-live-phase7-complete`: exactly three complete traces per `idp.login` workflow with expected service sets (T1/T2: idp+account+audit; T3: idp+audit), IdP roots, session and SHA-256 code links, searchable session values, non-indexed `otp.attempt`; real Keycloak tokens with issuer `http://localhost:9080/realms/tcs`, audience `tcs-api`, demo scope `tcs.read`; missing/invalid tokens 401, noaccess 403. L-09: one zero-retry real Chromium journey per run against the real stack (Playwright stats `expected:1, unexpected:0, flaky:0`; zero browser/JS errors; screenshots present) — real Keycloak login, three operation bars, deep-linked drawer with `otp.attempt` integer and indexed-key exclusion. No MSW, no TestJwtIssuer, no external-IdP substitution anywhere in the live path (verifier is stdlib HTTP against the real services).

## 5. L-10/L-11/L-12 and complete secret evidence: CONFIRMED (evidence audited)

- **L-10:** real DLQ records with exact original key/value and `UNDECODABLE`/source-partition/source-offset headers (raw consumer output inspected), `dead_letter` 0→1, subsequent full workflow passes in every run.
- **L-11:** host PostgreSQL pause → lag 11/1/11 (runs 1/2/3), bounded no-data checks while paused, unpause guaranteed by Python `finally` + shell trap, recovery with exactly three complete traces, **13 span rows = 13 distinct identities** per run, final lag 0 (every partition at log end) — no offset loss, no duplicates.
- **L-12:** 300/300 operations, 0 failed in every run (~302–308 s bounded), max sampled lag 0/16/28, final lag 0, all nine remaining services healthy with zero restarts and no OOM; CORS positive/negative verified. Explicitly finite smoke, not a profile-M benchmark.
- **Secret evidence:** the corrected verifier captures the stopped initial background generator (`04-background-summary.json` — audited digest-only, 32/36/32 hex fingerprints), merges `initial_background ∪ finite_load ∪ verifier_flows` before both scans, and the recorded unions **769/771/769** were re-derived and match; tokenized log scans (~3.9–4.0k tokens) and full textual PostgreSQL value scans (~51.3–51.5k values, no key-name filtering) show **zero matches** in every run; zero secret-attribute rows, zero malformed code hashes; no raw-secret ledger persisted. An independent sweep of all three run directories found no raw password/OTP/token values (only benign config-echo/benign-word occurrences).

## 6. Three consecutive clean runs, provenance, cleanup: CONFIRMED (independently recomputed)

- Runs 1–3 chained with `&&`, all PASS (483.4/482.6/495.7 s), cold (`down -v --remove-orphans` + full rebuild each). This gate **recomputed all three `run.json` SHA-256 values and all three 88-file evidence digests — every one matches** the recorded values (and the report's claims).
- Provenance: root HEAD `e7bb4c0…`, root tree `1c71cccd…` (679 files), nested tree `d7ad754a…` (68 files, unborn HEAD) identical across all six snapshots with start=end in every run. Drift check: the **nested tree recomputed today is byte-identical**; the current root tree differs only by exactly three post-run orchestration-bookkeeping files (`reports/7-live-complete.md`, `reports/7-final-review.md`, a `STATE.md` status edit) — file mtimes prove 678/679 recorded files byte-identical and zero drift in `tcs-v2/`, `deploy/`, `docker-compose.yml` or any code/config the checks exercise. Reports describing the runs and the STATE update cannot predate the runs; the accepted evidence therefore binds to the final code under review.
- Cleanup: `docker ps -a`/`volume ls`/`network ls` filtered by `tcs-phase7-live` all return empty (verified by this gate); only those resources were removed; local images and `/tmp` evidence remain as documented.

## 7. READMEs and documentation: CONFIRMED (with post-acceptance obligations)

- Root `README.md` exists and is complete (sections verified: architecture with the T1/T2/T3 call graph and secret policy; repository layout + nested-revision/SHA-pair workflow; prerequisites/ports; cold start with job/health checks; guided real UI journey; load-generator scenarios/controls/finite runs; real-Keycloak API examples with expected 200/401/403; verified checks and live evidence; development for starter/demo/UI; diagnostics incl. logs/metrics/PostgreSQL/Kafka/DLQ/outage drill; common failures; security/retention/cleanup). `opentelemetry-demo/README.md` covers the three-module business guide incl. the W3C propagator note. `CLAUDE.md` demo commands updated per `7-readme.md`.
- **Post-acceptance obligations (correctly pending, not blockers):** the nested demo repository still has an unborn HEAD by design — after this ACCEPT the orchestrator commits the nested repo, records the full demo SHA in the root README section, commits root, and records both final SHAs plus the final accepted evidence pointers (runs under `/tmp/tcs-live-phase7-complete`) in the execution report/STATE, per the README's own documented workflow. STATE currently and correctly shows "Acceptance is in progress".

## 8. Final gates — all independently re-run by this acceptance: CONFIRMED

| Gate | Result |
|---|---|
| `tcs-v2 mvn verify` | BUILD SUCCESS 2:19 — **365 tests** (domain 147, test-infra 12, persistence 2+33, starter 38, migrator 7, ingester 6+43, query-api 77), 0 F/E/S; `jacoco:check` met ×3; Spotless clean ×9 |
| `opentelemetry-demo ./mvnw verify` | BUILD SUCCESS 1:33 — **27 tests**, 0 F/E/S; IdpReviewIT 2/2; all three jars repackaged |
| Python/shell/JSON/diff | load-generator **17/17 OK**, verify suite **14/14 OK**, `bash -n`/`json.tool`/`git diff --check` (both repos) clean |
| UI gates | typecheck green; **37/37 Vitest** (7 files); **6/6 Chromium**; build green (108 modules); runtime JS+CSS **114,573 B gzip**; Lighthouse **100/100/100** with readiness/final-URL assertions |
| Live evidence | three PASS runs, hashes/unions/provenance/cleanup independently recomputed (items 5–6) |

Independent reviewer chain complete: `7-live-review` (4 findings) → `7-rereview` (1 residual) → `7-final-review` **APPROVE**, with every finding verified fixed in code/evidence by this gate. This acceptance did not rely on worker reports: all gates re-run, all hashes recomputed, all corrections read in the actual source.

## Blockers

None.

## Post-acceptance obligations (orchestrator)

1. Commit the nested `opentelemetry-demo` repository, record its full SHA in the root README revision section, commit root, and record both final SHAs in the execution report/STATE (the README documents this exact workflow; a root commit cannot contain its own SHA).
2. Update STATE to Phase 7-0 accepted with the final evidence pointers (`/tmp/tcs-live-phase7-complete/run{1,2,3}`, unions 769/771/769, this report) and refresh CLAUDE/KB references as applicable — in separate commits per the standing convention.
3. Do not start existing Phase 7-1…7-6 without a new brief.
