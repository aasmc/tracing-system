# Trace Collector System v2 — full-stack demo

This repository runs a complete trace path on Docker: three instrumented business services export OTLP/protobuf records to Kafka, TCS ingests them into PostgreSQL, and a React UI queries them through an OIDC-secured API. The demo produces three traces for one login and links them without storing credentials, OTPs, raw authorization codes, or tokens in traces or logs.

The full-stack entry point is this file. The business modules and their API are described in [opentelemetry-demo/README.md](opentelemetry-demo/README.md); the Kafka wire format is specified in [tcs-v2/otlp-kafka-export-tracing-starter/README.md](tcs-v2/otlp-kafka-export-tracing-starter/README.md).

**Verification status: Phase 7-0 ACCEPT.** `agent/orchestration/reports/7-acceptance.md` records the acceptance verdict and independently rerun gates; `7-final-review.md` records independent **APPROVE**. Three consecutive final cold runs in `7-live-complete.md` passed L-08…L-12 with real Keycloak and Chromium, real poison-record/DLQ handling, PostgreSQL pause/recovery, complete source provenance, and five-minute finite business load. The load is a smoke test, not a production capacity benchmark.

## Architecture

```mermaid
flowchart LR
    browser[Browser] -->|HTTP, loopback| ui[tc-ui]
    browser <-->|Authorization Code + S256| keycloak[Keycloak]
    ui -->|Bearer JWT| query[tc-query-api]
    query --> postgres[(PostgreSQL)]

    load[Business load generator] --> idp[idp-service]
    idp --> account[account-service]
    idp --> audit[audit-service]
    account --> audit

    idp -->|OTLP/protobuf| kafka[(Kafka<br/>otlp-traces)]
    account -->|OTLP/protobuf| kafka
    audit -->|OTLP/protobuf| kafka
    kafka --> ingester[tc-ingester]
    ingester --> postgres
    ingester -->|undecodable records| dlq[(Kafka<br/>otlp-traces.dlq)]
    migrator[tc-schema-migrator] --> postgres
```

There are **exactly three business services**. Their call graph and trace boundaries are:

| Trace | Top-level request | Calls in the trace |
|---|---|---|
| T1 | IdP `POST /demo/login/first-factor` | IdP → account password verification → audit login event |
| T2 | IdP `POST /demo/login/second-factor` | IdP → account OTP verification → audit login event |
| T3 | IdP `POST /demo/login/token` | IdP → audit token event |

Every downstream `RestClient` call propagates W3C `traceparent`. T1 and T2 share the searchable `idp.auth_session_id`. T2 and T3 share `oauth.authorization_code`, whose value is the **64-character lowercase SHA-256 hash** of the single-use code, never the code itself. Consequently, an `idp.login` operation starts with the session ID and follows the code hash to all three traces.

Additional searchable annotations are `user_id`, `client_id`, `auth.factor`, and `audit.event_type`. `otp.attempt` is deliberately **stored as an integer span attribute but not indexed**: it appears in span details and does not appear in the searchable-key list or produce attribute-search results. Passwords, OTPs, raw authorization codes, business access tokens, Keycloak passwords, and database passwords must never become annotation values or log messages.

## Repository layout and compatible revisions

The expected layout is:

```text
tracing-system/                  root git repository
├── docker-compose.yml
├── tcs-v2/                      TCS Maven reactor and starter
└── opentelemetry-demo/          independent nested git repository
    ├── idp-service/
    ├── account-service/
    ├── audit-service/
    └── ui-e2e/                  real Keycloak/Chromium journey
```

`opentelemetry-demo` is ignored by the root repository; it is **not** a submodule or a root-reactor module. Root Compose builds the two working trees together. Keep the demo at the revision paired with the root documentation/code; do not assume that two arbitrary `HEAD`s are compatible.

The accepted Phase 7-0 nested demo revision is **`62332b809729d8731dd8bdc41658a2df7309fe07`**. Acceptance verified that its content is byte-identical to the final live source tree (`d7ad754a12987d0b86240818ef6caa9728b7916934f3f96bf5e8adbad4f6da12`). Every final run also recorded the same root source tree (`1c71cccd3f3b3f534f679c88c6858504641df99b10ed2d22c38d2a35f52baf92`) at start and finish.

Use this revision and root-commit/execution-report workflow:

```bash
# Reproduce the accepted nested revision exactly.
DEMO_SHA=62332b809729d8731dd8bdc41658a2df7309fe07
test "$(git -C opentelemetry-demo rev-parse HEAD)" = "$DEMO_SHA"
# If a checkout is needed: git -C opentelemetry-demo checkout "$DEMO_SHA"

# Commit root separately. Only after that commit, obtain its SHA:
ROOT_SHA=$(git rev-parse HEAD)
# Record ROOT_SHA, DEMO_SHA, the final evidence paths, hashes, and fingerprint
# unions in the root execution report. A root commit cannot contain its own SHA.
```

After any nested update, repeat the demo build and full live verification before recording a new pair. The final evidence hashes and complete source provenance below bind the accepted results to their executed content.

## Prerequisites and ports

For normal runtime, **Docker with the Compose plugin is sufficient**; Java, Maven, Node.js, and Python are not required on the host. Docker builds install the TCS starter and its parent inside the image build. Allocate at least the recommended **4 CPUs, 8 GiB RAM, and 10 GiB free disk** for cold builds and the stack.

Reserve these loopback ports:

| Host address | Purpose |
|---|---|
| `http://localhost:8080` | TCS UI |
| `http://localhost:8081` | Query API; `/api/**` requires a Keycloak JWT |
| `http://localhost:8082` | IdP business API |
| `http://localhost:9080` | Keycloak realm and browser login |

All four bind to `127.0.0.1`. PostgreSQL, Kafka, account, audit, ingester, and Keycloak's management port are not published to the host. The nested demo's legacy Kafka-only Compose file was removed; use only the root stack and do not run a second host-9092 broker alongside it.

## Cold start

1. Create local configuration and replace **every** `replace-with-*` value. `.env` is git-ignored; never commit it or paste its real values into reports.

   ```bash
   cp .env.example .env
   chmod 600 .env
   # Edit .env: choose passwords for PostgreSQL, TCS roles, Keycloak admin,
   # Keycloak user "demo", and Keycloak user "noaccess".
   ```

   `.env.example` also supplies non-secret defaults: database `tracing`, PostgreSQL administrator name `tcs_admin`, Keycloak administrator name `admin`, and Kafka topic retention `21600000` ms (six hours). The chosen `DEMO_USER_PASSWORD` and `NOACCESS_USER_PASSWORD` are the passwords for the two UI users; they are not the synthetic business credentials.

2. From the repository root, cold-build and start everything:

   ```bash
   docker compose up --build
   ```

   Use `docker compose up --build -d` for detached mode. The three final accepted runs used the equivalent explicit sequence `docker compose --profile verify build` followed by `docker compose up -d`, after a cold `down -v --remove-orphans`.

3. Inspect health and the three one-shot jobs:

   ```bash
   docker compose ps -a
   docker compose logs --no-color kafka-init migrator keycloak-init
   curl -fsS http://localhost:8081/actuator/health
   curl -fsS http://localhost:8082/actuator/health
   curl -fsS http://localhost:9080/realms/tcs/.well-known/openid-configuration
   ```

   Expected steady state: `postgres`, `kafka`, `ingester`, `query-api`, `keycloak`, `idp-service`, `account-service`, `audit-service`, `tc-ui`, and the initial continuous `load-generator` are healthy. `kafka-init`, `migrator`, and `keycloak-init` show exit code **0**. Both Kafka topics have three partitions and replication factor 1.

Startup dependencies enforce this order:

- healthy PostgreSQL → successful migrator;
- healthy Kafka → successful topic initialization;
- healthy Keycloak → successful user/scope initialization;
- account and audit start after Kafka/Keycloak initialization, then IdP waits for both;
- ingester waits for the migrator, topics, and Keycloak initialization;
- query API waits for the migrator and Keycloak initialization;
- UI waits for a healthy query API and Keycloak initialization;
- continuous load starts only after healthy IdP and Keycloak initialization.

The migrator creates the schema and initial time partitions. The topic initializer creates/configures `otlp-traces` and `otlp-traces.dlq`. The Keycloak job creates/updates the synthetic `demo` and `noaccess` users and the role-gated `tcs.read` scope.

## Guided UI journey

1. Open **http://localhost:8080**. The UI redirects to Keycloak's Authorization Code + S256 flow.
2. Sign in as `demo` with the value chosen for `DEMO_USER_PASSWORD`. This user has realm role `tcs-reader` and may receive scope `tcs.read`.
3. Copy a generated `session_id` from a load-generator JSON line with **both** `"scenario":"success"` and `"outcome":"completed"`:

   ```bash
   docker compose logs --no-color load-generator
   ```

   Other scenarios intentionally add a rejected/corrected request or token replay and therefore produce more than three traces. Logs never contain passwords, OTPs, raw codes, or tokens; a session ID can also appear on an abandoned/failed workflow, so check both fields rather than selecting any line with a session. Alternatively, complete the deterministic `u-42` business workflow described in the demo README and copy its `sessionId`.
4. On the search page, add criterion `idp.auth_session_id` and paste the session ID. The search returns **T1 and T2**, not T3.
5. Select operation definition `idp.login`, linking key `idp.auth_session_id`, and the same value. The operation page shows **three timeline bars** ordered T1, T2, T3. Open each bar to inspect all three traces.
6. In T2, open the IdP or account second-factor span. Its details contain integer `otp.attempt` (`1` for an uncorrected successful attempt). The trace URL supports a deep link of the form `/traces/<trace-id>?span=<span-id>`, which opens that span's details drawer directly.
7. Confirm that `otp.attempt` is absent from the searchable-key options. Searching `attr.otp.attempt=1` returns no traces even though the attribute remains visible in stored span details. T2/T3 are connected by the SHA-256 `oauth.authorization_code` linking value.

For the negative authorization journey, sign out and sign in as `noaccess` with `NOACCESS_USER_PASSWORD`. Its Keycloak token is valid and has audience `tcs-api`, but the role-gated `tcs.read` scope is absent, so the query API returns **403**. The UI provides an account-switch path. Missing or invalid tokens produce **401**.

## Business load generator

The root Compose stack starts continuous business load by default. A “rate” unit is a complete login workflow, not an isolated HTTP request.

| Variable | Compose default / generator default | Contract |
|---|---|---|
| `LOAD_RATE` | `1` / `1.0` | Operations per second; finite, `0 < rate <= 10000` |
| `LOAD_WORKERS` | `2` / `2` | Worker, queue, and peak in-flight bound; integer `1…128` |
| `LOAD_USERS` | `50` / `50` | Synthetic user catalog size; integer `1…50` |
| `LOAD_DURATION` | unset / unset | Optional finite seconds; unset runs until a signal |
| `LOAD_SEED` | `42` / `0` | Integer seed for deterministic scenario selection and jitter |
| `LOAD_BASE_URL` | `http://idp-service:8082` in Compose / `http://localhost:8082` otherwise | Absolute HTTP(S) base URL without query/fragment |
| `LOAD_REQUEST_TIMEOUT` | `1.0` | Per-request seconds; finite, `0 < timeout <= 120` |

The deterministic scenario mix is 80% complete success; 10% wrong OTP followed by one corrected second-factor attempt; 5% bad password followed by a corrected new login; and 5% complete login followed by an expected single-use authorization-code replay rejection. Users are selected from `user-000`…`user-049`; server-issued sessions are never shared between operations.

First-factor network errors and HTTP 5xx receive at most three total attempts with 50 ms/100 ms backoff. Business 4xx responses are not blindly retried. Network/5xx outcomes at second factor or token exchange are ambiguous single-use steps, so the workflow is abandoned rather than replayed. Accepted work is drained and worker threads are joined on finite completion, SIGINT, or SIGTERM.

Useful controls:

```bash
# Freeze and resume the continuous process (this is not a graceful drain).
docker compose pause load-generator
docker compose unpause load-generator

# Stop scheduling, drain accepted work, and join workers.
docker compose stop load-generator

# Start a fresh generator process after a stop; in-memory workflow state is not resumed.
docker compose start load-generator

# Observe safe JSON operation counters, outcomes, scenarios, and successful session IDs.
docker compose logs -f --no-color load-generator
```

The documented finite five-minute run used exactly:

```bash
docker compose stop load-generator
docker compose --profile verify run --rm --no-deps \
  -e LOAD_DURATION=300 -e LOAD_RATE=1 -e LOAD_WORKERS=2 -e LOAD_SEED=42 \
  load-generator
```

A clean summary has `"event":"summary"`, `operations_started=300`, `operations_completed=300`, and `operations_failed=0` for this seed/rate in the final accepted runs. It also contains digest-only `secret_fingerprints` and `secret_fingerprint_count` for complete leak scanning, never a raw-secret ledger. A finite/signalled run exits 1 if any operation failed or was unexpectedly/ambiguously abandoned, otherwise 0; configuration errors exit 2. Stop the background generator before a deterministic finite run so their traffic does not overlap.

## Query API with real Keycloak tokens

The public client is `tcs-ui`; direct-password grants are disabled. Tokens come from the real Authorization Code + S256 flow at Keycloak realm `tcs`. The automated verifier performs that flow separately for `demo` and `noaccess` on every live run and then calls the secured API.

For manual calls, the following host wrappers invoke the **same** `verifier.keycloak_token` implementation used by the live tests. Python 3 and curl are needed only for these manual commands. The shell wrappers themselves were not separately counted as live checks.

```bash
# From the repository root. Do not put passwords on a command line.
read -rsp 'Keycloak demo password: ' DEMO_USER_PASSWORD; echo; export DEMO_USER_PASSWORD
read -rsp 'Keycloak noaccess password: ' NOACCESS_USER_PASSWORD; echo; export NOACCESS_USER_PASSWORD

keycloak_token() {
  KEYCLOAK_URL=http://localhost:9080 PYTHONPATH="$PWD/deploy/demo/verify" \
    python3 -c 'import os, sys; from verifier import keycloak_token; print(keycloak_token(sys.argv[1], os.environ[sys.argv[2]]))' \
    "$1" "$2"
}
DEMO_TOKEN=$(keycloak_token demo DEMO_USER_PASSWORD)
NOACCESS_TOKEN=$(keycloak_token noaccess NOACCESS_USER_PASSWORD)
```

Do not print or commit the token variables. Given a completed workflow's copied session ID:

```bash
SESSION_ID='as-replace-with-copied-session-id'

# Reader token: expected 200 and three traces after TCS has caught up.
curl -fsS -G http://localhost:8081/api/v2/business-operations/idp.login \
  -H "Authorization: Bearer $DEMO_TOKEN" \
  --data-urlencode key=idp.auth_session_id \
  --data-urlencode "value=$SESSION_ID" | python3 -m json.tool

# Direct trace search: expected 200 with T1 and T2.
curl -fsS -G http://localhost:8081/api/v2/traces \
  -H "Authorization: Bearer $DEMO_TOKEN" \
  --data-urlencode "attr.idp.auth_session_id=$SESSION_ID" \
  --data-urlencode limit=100 | python3 -m json.tool

# Stored but non-indexed: expected 200 with an empty traces array.
curl -fsS -G http://localhost:8081/api/v2/traces \
  -H "Authorization: Bearer $DEMO_TOKEN" \
  --data-urlencode attr.otp.attempt=1 \
  --data-urlencode limit=100 | python3 -m json.tool

# Expected status codes: no token 401, malformed token 401, valid noaccess JWT 403.
curl -sS -o /dev/null -w 'missing: %{http_code}\n' \
  http://localhost:8081/api/v2/attribute-keys
curl -sS -o /dev/null -w 'invalid: %{http_code}\n' \
  -H 'Authorization: Bearer invalid-token' http://localhost:8081/api/v2/attribute-keys
curl -sS -o /dev/null -w 'noaccess: %{http_code}\n' \
  -H "Authorization: Bearer $NOACCESS_TOKEN" http://localhost:8081/api/v2/attribute-keys
```

The reader token observed in every live run had issuer `http://localhost:9080/realms/tcs`, audience `tcs-api`, and scope `openid profile tcs.read`. The API validates the public issuer while retrieving JWKS through the internal `keycloak:8080` address.

**Business tokens are not OIDC tokens.** `POST /demo/login/token` returns a synthetic opaque `at-…` value for demonstrating business tracing. It is not signed by Keycloak and must not be used as the query API's Bearer token. Conversely, the Keycloak `demo`/`noaccess` passwords are UI identities, not the synthetic `u-42`/`user-*` business credentials.

The canonical endpoint and ProblemDetail contract is [tc-query-api.openapi.yaml](tcs-v2/tc-query-api/src/main/resources/openapi/tc-query-api.openapi.yaml).

## Verified checks and live evidence

### Fast static/unit gates

Final Phase 7-0 acceptance independently reran these commands:

```bash
python3 -B -m unittest discover -s deploy/demo/load-generator -v
python3 -B -m unittest discover -s deploy/demo/verify -v
```

Accepted result: **17/17 load-generator tests** and **14/14 verifier/evidence tests** passed. The verifier/evidence total includes **10/10 Compose contract tests** plus secret-scan/provenance coverage; the generator suite includes the bounded real loopback HTTP smoke and exact secret-fingerprint summary coverage. No live service is needed for these two commands.

### Complete real smoke, browser, DLQ, outage, and load gate

Use the wrapper rather than assembling a partial live proof:

```bash
deploy/demo/verify/run-live.sh /tmp/tcs-live-phase7-complete/run1
deploy/demo/verify/run-live.sh /tmp/tcs-live-phase7-complete/run2
deploy/demo/verify/run-live.sh /tmp/tcs-live-phase7-complete/run3
```

For a new verification, use a new, non-existent evidence directory per run. The final accepted sequence used the three `/tmp/tcs-live-phase7-complete/run{1,2,3}` paths above, chained with `&&`; overall exit was 0 and total wrapper wall time was 1471.217 seconds. Each run performs a cold `down -v`, builds all nine local images, starts the stack, waits for health/jobs, captures and stops the initial background load, and then runs the following real checks:

```bash
docker compose --profile verify run --rm --no-deps verifier workflow
cd opentelemetry-demo/ui-e2e
npm ci
npx playwright install chromium
npm test
cd ../..
docker compose pause postgres
docker compose unpause postgres
docker compose --profile verify run --rm --no-deps \
  -e LOAD_DURATION=300 -e LOAD_RATE=1 -e LOAD_WORKERS=2 -e LOAD_SEED=42 load-generator
```

Around those commands, `live_smoke.py` also uses real Kafka console producer/consumer and consumer-group commands plus PostgreSQL `psql`. The Playwright test is one zero-retry, headless Chromium journey against the real UI and Keycloak—no MSW, fake token issuer, or substitute server. It requires the workflow/session/span variables supplied by the wrapper; running bare `npm test` without that environment is not the supported live procedure.

`run-live.sh` sets `COMPOSE_PROJECT_NAME=tcs-phase7-live`, disables `.env` loading, and generates runtime-only passwords for any absent required value. Its EXIT/INT/TERM trap and Python `finally` unpause PostgreSQL and remove only that project's containers, volumes, and networks. Evidence files and local images remain for inspection.

Final accepted evidence from `agent/orchestration/reports/7-live-complete.md`, independently recomputed by final review and acceptance:

| Run | Result / elapsed seconds | Evidence SHA-256 | `run.json` SHA-256 | Secret fingerprint union |
|---|---|---|---|---:|
| 1 | PASS, L-08…L-12 / 483.355 | `8f38624406c3b3b067afffbc3f4471d8a078808756a852b7b26ab620544c91db` | `e9136142db1a460bcc6875a1a289287d9bf8b4296b6b8c06bdf44bb60f61e983` | **769** |
| 2 | PASS, L-08…L-12 / 482.608 | `c0b2e40ebe2cea7d7cfa84e3566c6744238dad95c38500d64c0d90784c0ded0f` | `67ead030ac88f98e19603e34754778330415898acb9020bf1deed2461d87e814` | **771** |
| 3 | PASS, L-08…L-12 / 495.741 | `7de9ef6558afc11b68f4df0237de70cb04c34f7d49bb9ec6294109550981a357` | `2db80d4cb502bff6381ba5ffb6c50cd5d28375d4f99ad374df2eecdde906fffc` | **769** |

Final evidence is under `/tmp/tcs-live-phase7-complete/run{1,2,3}/`, including each run's `run.json` and `source-provenance.json`. Every source tree was identical at start/finish and across all three runs. Each 88-file evidence digest and each `run.json` hash was independently recomputed by the acceptance gate.

Expected proof, not merely successful process exit:

- **L-08:** exactly three complete traces; expected services and IdP roots; session/code-hash linking; `otp.attempt` stored but not searchable; real token claims; 200/401/403 and positive/negative CORS.
- **L-09:** one real Chromium journey passed with zero browser/JS errors, three bars, all three traces, and a deep-linked T2 span drawer.
- **L-10:** genuinely invalid protobuf preserves its original key/value in the real DLQ with `tcs-dlq-reason:UNDECODABLE`, source partition/offset headers, an incremented `dead_letter` metric, and successful subsequent ingestion.
- **L-11:** paused PostgreSQL produced lag **11/1/11** in runs 1/2/3 and bounded no-data query results; recovery exposed exactly three traces, 13 rows equal 13 distinct `(trace_id, span_id)` identities, final lag 0, and no offset loss.
- **L-12:** each finite run completed 300/300 operations with 0 failures. Durations were **301.844/307.525/306.084 seconds**; maximum sampled lag was **0/16/28** against the enforced bound 500; final lag was 0. All nine remaining long-running services stayed healthy with zero restarts/OOM.
- **Complete secret evidence:** the stopped initial background generator contributed 32/36/32 fingerprints from 8/9/8 clean operations. The verifier merged `initial_background ∪ finite_load ∪ verifier_flows` before both scans, producing the **769/771/769** unions above. Tokenized log scans and all-textual PostgreSQL value scans found zero secret matches in every run; secret-attribute and malformed-code-hash counts were also zero, with no raw-secret ledger persisted.

## Development

Runtime images do not use host `target` output or the host Maven repository. For source development, install Java 25 and Maven for TCS; use the demo's Maven wrapper. Node.js/npm are needed for UI work, and Python 3 for the stdlib verification tools.

### TCS starter, parent, and reactor

The demo resolves `ru.aasmc:otlp-kafka-export-tracing-starter:0.1.0-SNAPSHOT` from the local Maven repository. Install **both the starter and its `trace-collector` parent** before testing demo changes:

```bash
cd tcs-v2
mvn install -pl otlp-kafka-export-tracing-starter -am -DskipTests
mvn verify
```

`mvn verify` runs domain unit tests, full-context integration tests with Testcontainers PostgreSQL/Kafka, Spotless, and JaCoCo. Docker is therefore required for the complete TCS reactor verify. Final Phase 7-0 acceptance independently recorded **365 tests, 0 failures/errors/skips**, with all three JaCoCo gates and Spotless across all nine modules green. To format, run `mvn spotless:apply`.

### Three-module demo

```bash
cd opentelemetry-demo
./mvnw verify
```

Final Phase 7-0 acceptance independently recorded **27/27 tests passed, 0 failures/errors/skips**: 3 Surefire tests plus 24 Failsafe integration tests (IdP 11, account 8, audit 5). The IdP total includes the atomic-second-factor and issuing-client-binding regressions. The command also runs Spotless, JaCoCo, test-JAR packaging, and executable-JAR repackaging. Use `./mvnw spotless:apply` before verification when formatting Java changes.

### TCS UI

```bash
cd tcs-v2/tc-ui
npm ci
npm run generate-api
npm run typecheck
npm test
npx playwright install chromium
npm run test:e2e
npm run test:a11y
npm run build
```

Final Phase 7-0 acceptance independently reran **37/37 Vitest tests in 7 files**, **6/6 Chromium tests**, successful typecheck/generation/build, and Lighthouse accessibility **100/100/100** for search, trace/open drawer, and operation screens. `test:e2e` and Lighthouse use the UI's MSW fixture application; they are deterministic component/E2E gates, not substitutes for the separate real-Keycloak journey under `opentelemetry-demo/ui-e2e`. `build` regenerates the API types from the committed OpenAPI YAML before TypeScript and Vite run.

## Diagnostics

All inspection commands below run from the repository root. They avoid printing `.env` or supplying PostgreSQL superuser passwords on a command line.

### Logs, health, and metrics

```bash
docker compose ps -a
docker compose logs --no-color --tail=200 ingester query-api idp-service account-service audit-service
docker compose logs --no-color kafka-init migrator keycloak-init
curl -fsS http://localhost:8081/actuator/health
curl -fsS http://localhost:8082/actuator/health

# Ingester health/metrics are intentionally internal, not host-published.
docker compose exec -T ingester wget -qO- http://127.0.0.1:8080/actuator/health
docker compose exec -T ingester wget -qO- http://127.0.0.1:8080/actuator/prometheus
```

The live DLQ check reads `tcs_ingest_records_total{outcome="dead_letter",…}` from the Prometheus endpoint. The query API health endpoint is public; `/api/**` remains secured.

### PostgreSQL

Use the container's existing database/user environment without echoing it:

```bash
docker compose exec -T postgres sh -c \
  'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1 -c "SELECT count(*) AS spans FROM tc.span;"'
docker compose exec -T postgres sh -c \
  'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1 -c "SELECT key, count(*) FROM tc.trace_attribute GROUP BY key ORDER BY key;"'
```

For a specific recovered operation, the live verifier compares total span rows with `count(DISTINCT (trace_id, span_id))`; equality proves no duplicate logical span identities after recovery. Do not run broad queries containing passwords, OTPs, raw codes, or tokens.

### Kafka, lag, and DLQ

```bash
docker compose exec -T kafka /opt/kafka/bin/kafka-topics.sh \
  --bootstrap-server 127.0.0.1:9092 --describe
docker compose exec -T kafka /opt/kafka/bin/kafka-consumer-groups.sh \
  --bootstrap-server 127.0.0.1:9092 --describe --group tc-ingester

docker compose exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server 127.0.0.1:9092 --topic otlp-traces.dlq \
  --from-beginning --max-messages 1 --timeout-ms 20000 \
  --property print.key=true --property print.value=true --property print.headers=true \
  --property 'key.separator=|'
```

The live poison check writes a unique ASCII record beginning `not-protobuf-` to `otlp-traces`, then reads it from the DLQ with the consumer command above. Its exact producer/metric primitives are:

```bash
# Producer stdin is: <32-lowercase-hex-key> TAB not-protobuf-<unique-suffix> NEWLINE.
docker compose exec -T kafka /opt/kafka/bin/kafka-console-producer.sh \
  --bootstrap-server 127.0.0.1:9092 --topic otlp-traces \
  --property parse.key=true --property $'key.separator=\t'

docker compose --profile verify run --rm --no-deps verifier metric
```

The wrapper supplies unique input non-interactively and asserts original bytes, headers, metric growth, and a subsequent complete workflow; the producer alone is only a diagnostic primitive. Kafka may warn that `--property` is deprecated in favor of `--formatter-property`; the 7-live report treats that tooling warning separately from assertions.

### PostgreSQL outage drill

The supported outage drill is the complete `run-live.sh` wrapper, whose traps are mandatory for unattended runs. Its exact outage primitives are:

```bash
docker compose pause postgres
docker compose --profile verify run --rm --no-deps verifier login
# Poll lag and make two bounded assert-absent calls; never expect a normal 404 during the pause.
docker compose unpause postgres
# The verifier then waits for exactly three recovered traces and checks identities and zero lag.
```

If manually pausing PostgreSQL for any reason, install an EXIT trap first and always unpause:

```bash
cleanup_postgres() { docker compose unpause postgres >/dev/null 2>&1 || true; }
trap cleanup_postgres EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
docker compose pause postgres
# Run bounded diagnostics here.
docker compose unpause postgres
trap - EXIT INT TERM
```

A paused query is expected to time out or return bounded no-data behavior, not necessarily 404. Recovery completeness, distinct identities, and zero Kafka lag are the correctness checks.

### Common failures

| Symptom | Checks and correction |
|---|---|
| Compose says a required variable is unset | Copy `.env.example` to `.env` and replace every placeholder. Do not bypass this with committed credentials. The live wrapper is the only documented path that generates ephemeral values automatically. |
| Loopback bind fails on 8080/8081/8082/9080 | Stop the process/container using that port. The nested legacy Kafka-only Compose workflow has been removed; use the root stack and do not start a second host-9092 broker alongside it. |
| A bootstrap job is not `Exited (0)` | Inspect that job and its healthy prerequisite. Do not start dependents manually and mistake that for a valid cold start; fix the root cause and recreate the stack. |
| UI login/callback fails | Use exactly `localhost` rather than `127.0.0.1`, port 9080 for Keycloak, and port 8080 for the UI. The registered callback is `http://localhost:8080/auth/callback`. Verify the chosen user password and `keycloak-init` logs. |
| API returns 401 | Obtain a fresh real Keycloak JWT through Authorization Code + S256; a synthetic business `at-…` token is invalid here. |
| API returns 403 for `noaccess` | This is expected: valid issuer/audience but no role-gated `tcs.read` scope. Use `demo` for reader access. |
| Search finds no new operation | Wait for export/ingestion (the verifier allows 120 seconds), confirm all services/jobs are healthy, inspect generator outcomes, ingester logs, topic topology, and `tc-ingester` lag. Remember the one-hour TCS retention window. |
| CORS fails | The allowed UI origin is exactly `http://localhost:8080`. Other origins receive no allow-origin header; the live negative check returned 403. |
| Containers restart, are OOM-killed, or cold builds exhaust resources | Check `docker compose ps -a` and Docker Desktop resource allocation. Raise CPU/RAM/disk toward or above the recommendation; do not describe an undersized run as a benchmark. |
| State looks stale after configuration/credential changes | Use `docker compose down -v --remove-orphans` when intentional destruction of the PostgreSQL demo database is acceptable (Kafka container data is removed by either `down`), then cold-start again. |

## Security, retention, and cleanup

This is a **local synthetic-data demo**, not a production deployment:

- HTTP and Keycloak hostname settings are loopback-oriented; there is no TLS, external HA, or production identity lifecycle.
- Kafka is a single internal KRaft node with replication factor 1 and no client authentication. PostgreSQL is not host-published. Application database roles are least-privilege; only the migrator receives schema ownership through `tc_owner`.
- The UI uses a public OIDC client with Authorization Code + S256. `tcs.read` is gated by `tcs-reader`; audience `tcs-api` and issuer are validated.
- JVM and Python images run as non-root UID/GID 10001. Services have CPU/memory limits and `no-new-privileges`; no Docker socket is mounted and no service is privileged.
- Business users, passwords, OTPs, authorization codes, and `at-…` tokens are synthetic. Account stores only password/OTP hashes in its catalog; IdP stores only authorization-code hashes in login state. Raw secrets must stay out of traces, logs, evidence, and git.
- IdP sessions, IdP code state, and audit events are in memory and bounded at 1,000 entries each. Restarting a business service loses that state; starting a stopped generator starts a new process rather than resuming workflow state.
- TCS retains trace data for **one hour** and maintains time partitions. Kafka topic retention defaults independently to **six hours** (`KAFKA_TOPIC_RETENTION_MS=21600000`); topic retention is not an extension of the TCS query window.
- The five-minute load evidence demonstrates correctness and bounded operation under this profile only. It is not a production benchmark or a capacity claim.

Stop versus destroy:

```bash
# Stop/remove containers and networks, preserving named volumes and local images.
# PostgreSQL's named volume survives; Kafka's container-local data does not.
docker compose down --remove-orphans

# Also delete this project's named volumes, including the PostgreSQL database.
# Kafka container data has already been removed with its container.
docker compose down -v --remove-orphans
```

The live wrapper always performs the destructive `down -v` for its isolated `tcs-phase7-live` project. It intentionally leaves evidence and local images. Remove evidence only after retaining any required report data:

```bash
rm -rf /tmp/tcs-live-phase7-complete
```

Generated development artifacts can be removed when no longer needed:

```bash
cd tcs-v2 && mvn clean
cd ../opentelemetry-demo && ./mvnw clean
rm -rf ui-e2e/node_modules ui-e2e/test-results
cd ../tcs-v2/tc-ui
rm -rf node_modules dist .lighthouse test-results public/mockServiceWorker.js src/api/generated
```

`src/api/generated` is regenerated by `npm run generate-api` or `npm run build`. Remove the root `.env` separately if it is no longer needed; never include it in cleanup logs, patches, or commits. Local Docker images are also retained by both normal cleanup paths; remove only explicitly named demo images if disk reclamation is required, rather than running a broad Docker prune.

## Execution references

- `agent/orchestration/reports/7-infra.md` — Compose/infrastructure contract and image checks.
- `agent/orchestration/reports/7-java-review-fix.md` — atomic second factor, issuing-client binding, and final **27/27** demo verification.
- `agent/orchestration/reports/7-review-fix.md` — complete secret/provenance coverage, **17/17** generator tests, and final verifier/evidence suite corrections (accepted as **14/14**).
- `agent/orchestration/reports/7-live-complete.md` — three final passing cold L-08…L-12 runs, source provenance, evidence paths/hashes, and **769/771/769** fingerprint unions.
- `agent/orchestration/reports/7-final-review.md` — independent **APPROVE**.
- `agent/orchestration/reports/7-acceptance.md` — **ACCEPT**, independently rerun build/test/UI gates, recomputed evidence, and final cleanup verification.
- `agent/orchestration/reports/6-acceptance.md` — original accepted **37 unit / 6 Chromium / Lighthouse 100×3** UI gates, rerun again by Phase 7-0 acceptance.
