# Report 7-live — Phase 7-0 live Compose verifier and real UI E2E

**Status:** DONE — L-08…L-12 passed in three consecutive cold live runs on unchanged final code. This is execution evidence, not an independent-review approval.

## Implementation

- `deploy/demo/verify/verifier.py` — stdlib HTTP verifier. Executes the complete IdP first-factor/second-factor/token workflow; performs real Keycloak Authorization Code + S256 login for `demo` and `noaccess`; validates JWT claims through the secured query API; waits with a 120-second bound for exactly three **complete** traces; checks services, roots, timeline, session/code links, SHA-256 code values, searchable/non-indexed attributes, 401/403 paths, and positive/negative CORS. It never emits raw codes, passwords, or access tokens.
- `deploy/demo/verify/live_smoke.py` — bounded host orchestration for cold build/start, container/image/job evidence, Playwright, real Kafka poison/DLQ checks, PostgreSQL pause/recovery, Kafka lag, PostgreSQL identity/attribute queries, finite load, log scanning, OOM/restart checks, and per-file SHA-256 evidence.
- `deploy/demo/verify/run-live.sh` — generates runtime-only passwords when absent, disables `.env` loading, and traps EXIT/INT/TERM. Both the shell trap and Python `finally` unpause PostgreSQL; the shell removes only the `tcs-phase7-live` Compose containers/volumes/networks.
- `deploy/docker/verifier.Dockerfile` and `deploy/docker/load-generator.Dockerfile` — pinned non-root Python images containing the real programs. `docker-compose.yml` now builds them and invokes the actual verifier/load entrypoints instead of exit-64 placeholders. The load service uses the implemented `LOAD_BASE_URL` contract; ingester exposes `health,prometheus`.
- `opentelemetry-demo/ui-e2e/package.json`, `package-lock.json`, `playwright.config.ts`, and `journey.spec.ts` — pinned Playwright 1.55.0, one zero-retry headless Chromium journey, no MSW or server substitute. It logs into real Keycloak, searches the real API through the UI, opens all three traces, and checks the deep-linked `otp.attempt` drawer and indexed-key exclusion. Browser `pageerror` and error-console events must be empty. Screenshots and JSON results are saved as evidence. `opentelemetry-demo/.gitignore` excludes only UI E2E dependencies/results.
- `deploy/keycloak/init-users.sh` and `tcs-realm.json` — raw-JSON client-scope/mapper creation, PUT scope links, role-ID scope mapping, idempotent username lookup, complete synthetic profiles, and a client-level `tcs-api` audience mapper. Demo receives `tcs.read`; noaccess receives a valid audience token without that scope and therefore reaches authorization (403).
- `deploy/docker/tcs-jvm.Dockerfile` and `demo-jvm.Dockerfile` — use `-DskipTests`, not `maven.test.skip=true`, so declared reactor test JARs are packaged while tests are not executed.
- `tcs-v2/tc-schema-migrator/pom.xml` — adds the runtime PostgreSQL driver. `tcs-v2/tc-ingester/pom.xml` — adds Spring MVC and the Prometheus registry so the real health/metric listeners exist.
- `docker-compose.yml` also uses the PostgreSQL 18 volume root `/var/lib/postgresql` and enables explicit HTTP plus non-strict internal bootstrap hostname handling for loopback Keycloak. No Docker socket is mounted.
- No Java test file, README, KB, commit, or existing Phase 7-1…7-6 work was changed by this packet.

## Exact execution

Static checks:

```bash
python3 -B deploy/demo/verify/test_compose_contract.py
python3 -B -m unittest discover -s deploy/demo/load-generator -v
bash -n deploy/demo/verify/run-live.sh deploy/keycloak/init-users.sh
python3 -m json.tool deploy/keycloak/tcs-realm.json
git diff --check
git -C opentelemetry-demo diff --check
```

Results: Compose contract **10/10 OK**, load generator **16/16 OK**, shell/JSON/diff checks exit 0.

Final cold runs (the wrapper generates passwords in memory and sets `COMPOSE_DISABLE_ENV_FILE=1` and `COMPOSE_PROJECT_NAME=tcs-phase7-live`):

```bash
deploy/demo/verify/run-live.sh /tmp/tcs-live-phase7-final/run1
deploy/demo/verify/run-live.sh /tmp/tcs-live-phase7-final/run2
deploy/demo/verify/run-live.sh /tmp/tcs-live-phase7-final/run3
```

They were invoked consecutively with `&&`; overall exit was 0. Each wrapper performs:

```bash
docker compose --profile verify down -v --remove-orphans
docker compose --profile verify build
docker compose up -d
docker compose stop load-generator
docker compose --profile verify run --rm --no-deps verifier workflow
npm ci
npx playwright install chromium
npm test
docker compose pause postgres
docker compose unpause postgres
docker compose --profile verify run --rm --no-deps \
  -e LOAD_DURATION=300 -e LOAD_RATE=1 -e LOAD_WORKERS=2 -e LOAD_SEED=42 load-generator
docker compose --profile verify down -v --remove-orphans
```

`npm` commands run in `opentelemetry-demo/ui-e2e`. Kafka console producer/consumer, consumer-group describe, and PostgreSQL `psql` commands are executed with `docker compose exec -T` by `live_smoke.py`; no host Kafka/PostgreSQL substitute is used.

## Startup and health evidence

Each run cold-built all nine local images, started the stack, and recorded image IDs in `images.json` plus container state in `startup.json`.

- Healthy long-running services in every run: `postgres`, `kafka`, `ingester`, `query-api`, `keycloak`, `idp-service`, `account-service`, `audit-service`, `tc-ui`, and the initial `load-generator`.
- Exit 0 bootstrap jobs in every run: `kafka-init`, `migrator`, `keycloak-init`.
- Both `otlp-traces` and `otlp-traces.dlq` had three partitions and RF=1. The verifier image was built and executed repeatedly through its `verify` profile rather than left as a startup placeholder.
- The background generator was stopped after its startup health evidence so deterministic checks and the separate finite L-12 run did not overlap.

## Three-run hashes and results

`evidence_sha256` is computed from every evidence file except `run.json`; `run_json_sha256` hashes the complete machine result. Paths are outside either git repository.

| Run | Result | Elapsed seconds | Evidence SHA-256 | `run.json` SHA-256 |
|---|---|---:|---|---|
| 1 | PASS, L-08…L-12 | 471.238 | `e82fa2b52ad7617fc75e4c06f7555f4cd91a9dcca6114e1bd0508c55817f0ddb` | `1124514e61dea2c5104bbb1b6c0868f834c8e5e45cddaba1314b1e70c3c29ce6` |
| 2 | PASS, L-08…L-12 | 482.933 | `d3313739c07adca77cedfa2401d17c07d60e82006b9e42d06dbcef4c2658f536` | `2612c5f5c0783241707cccae24f828ccfa2827ec159066caa090235a75552e35` |
| 3 | PASS, L-08…L-12 | 477.666 | `aa2a64d8a6f37cdfe059e428ae6c03afc870cabe4227afaf08dc7d06d769c6cc` | `4a86a640f0dcefeca63f7064e35ca22f605be70868cebc857a6f3aa581799d3d` |

Machine summary: `/tmp/tcs-live-phase7-final/summary.json`. Full evidence: `/tmp/tcs-live-phase7-final/run{1,2,3}/`.

## Per-check evidence

- **L-08:** Every run produced a known `u-42` workflow and returned exactly three traces in first-factor → second-factor → token order. T1/T2 contained IdP, account, and audit; T3 contained IdP and audit. All roots were IdP server spans, with no trace errors or truncation. Session linking connected T1/T2 and hashed-code linking connected T2/T3; operation start matched T1. `oauth.authorization_code` was the expected 64-character SHA-256 value. Session search returned exactly T1/T2; `otp.attempt=1` search returned no rows. The real Keycloak demo token had issuer `http://localhost:9080/realms/tcs`, audience `tcs-api`, and scope `openid profile tcs.read`. See each `l08.json` and `10-l08-workflow.stdout`.
- **L-09:** All three Playwright runs passed one zero-retry real Chromium test. Each opened T1/T2/T3, displayed three operation bars, opened the deep-linked T2 span drawer, showed `otp.attempt` as integer `1`, and found no `otp.attempt` indexed-key option. Browser/JS error count was zero. `11-l09-playwright.stdout`, `l09-playwright.json`, and the two PNGs per run contain evidence. Missing/invalid tokens were 401 and noaccess was 403 in every API verification.
- **L-10:** Unique ASCII bytes beginning `not-protobuf-` were genuinely invalid protobuf (invalid wire type). Each real DLQ record preserved the original key/value and included `tcs-dlq-reason:UNDECODABLE`, source partition, and source offset. `dead_letter` increased 0→1 and another complete three-trace workflow passed in every run. Example: run 1 `12-l10-dlq.stdout` records source `partition=2`, `offset=28`, key `caf70c4156304b568ab9c9ce9f686577`, and exact original value.
- **L-11:** PostgreSQL was paused from the host before the business workflow. Total consumer lag increased to **7 / 3 / 1** in runs 1/2/3. Two bounded operation queries per run returned no data (the paused database caused a bounded timeout); any trace-bearing response would have failed. Python `finally` and the shell trap both guaranteed unpause. Recovery returned exactly three complete traces. PostgreSQL showed **13 rows = 13 distinct `(trace_id, span_id)` identities** in every run, and every Kafka partition's current offset equaled log-end offset (total lag 0), proving no offset loss. See `13-l11-*`.
- **L-12:** CORS positive was 200 with the UI origin; negative was 403 with no allow-origin header. Finite load durations were **302.448 / 302.250 / 301.664 seconds**, with **300 started/completed and 0 failed** in each run. Maximum sampled lag was **22 / 17 / 17**, below the enforced bound 500, and final lag was 0 in each run. All nine remaining long-running services were healthy with zero restarts and no OOM. Runtime-password/OTP log scans, raw business-secret trace checks, and PostgreSQL secret-key/hash scans found zero leaks. This is explicitly a finite business smoke, **not a profile-M benchmark**. See `14-l12-*` and each `run.json`.

## Cleanup, corrections, and limits

- After the final sequence, Docker listing filters for `tcs-phase7-live` returned **0 containers, 0 volumes, and 0 networks**. Local images and `/tmp` evidence remain; no unrelated resource was removed.
- Earlier development attempts failed on real issues (image tags, test-JAR packaging, PostgreSQL 18 mounts, Keycloak HTTP/scope/cookie/user setup, runtime listeners, DLQ framing, and lag parsing) and were not counted. An intermittent initially partial trace summary caused the final verifier to wait for complete topology; the three reported runs were all executed after that change.
- The paused-query observation is deliberately reported as a bounded timeout/no-data result, not as a normal 404. Recovery completeness, distinct identities, and zero lag supply the subsequent correctness proof.
- Kafka CLI reports that `--property` is deprecated in favor of `--formatter-property`; it is a tooling warning, not a failed assertion. The pinned Playwright 1.55.0 installation also reported two high-severity npm dependency advisories; no live check used MSW or an alternate browser/server.
- No unresolved L-08…L-12 blocker remains. No independent self-approval is claimed.
