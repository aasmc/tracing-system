# Report 7-infra — Phase 7-0 infrastructure and Compose contract

**Status:** DONE for the static/infrastructure packet; live full-stack acceptance remains pending by instruction.

## L-07 test-first evidence

- **RED before `docker-compose.yml` existed:** `python3 deploy/demo/verify/test_compose_contract.py` exited **5** with `FileNotFoundError: .../docker-compose.yml` from `ComposeContract.setUpClass`; 0 tests ran. This is the expected missing-implementation red state.
- **GREEN after implementation:** final `python3 -B deploy/demo/verify/test_compose_contract.py` exited **0**: **10/10 tests OK**. The stdlib/`unittest` test invokes `docker compose --profile verify config --format json`, parses JSON without PyYAML, supplies synthetic passwords only through the process environment, and sets `COMPOSE_DISABLE_ENV_FILE=1`; it never reads or requires `.env`.
- Coverage includes exactly three `demo.role=business` services, required service/image/build inventories, four loopback-only publications, bounded health deadlines, healthy/completed dependency gates, networks, least-privilege database users, no Docker socket/privileged services, CPU/memory limits, UTC/JVM/pool settings, concurrency 3, Kafka topic init settings, public Keycloak client/role-gated scope initialization, internal JWKS plus public issuer/audience, required password placeholders, and ignore rules.

## Implemented files

- `docker-compose.yml` — 14 services: `postgres`, `kafka`, `kafka-init`, `migrator`, `ingester`, `query-api`, `keycloak`, `keycloak-init`, exactly three business services (`idp-service`, `account-service`, `audit-service`), `tc-ui`, `load-generator`, and profile-gated `verifier`. Only UI `8080`, query `8081`, IdP `8082`, and Keycloak `9080` publish to `127.0.0.1`. Backend network is internal; all services have `no-new-privileges`, UTC and Compose resource limits; JVMs have bounded RAM and reduced pools.
- `deploy/docker/tcs-jvm.Dockerfile` — parameterized `MODULE` build for the TCS deployables, clean Maven reactor package, and the actual `*-exec.jar` Boot classifier. Runtime is Java 25 Alpine JRE as UID/GID `10001`.
- `deploy/docker/demo-jvm.Dockerfile` — parameterized build for each demo module. It installs `otlp-kafka-export-tracing-starter` **with the `trace-collector` parent via `-am install`** before packaging the selected demo Boot jar; no host Maven repository or pre-existing `target` is used.
- `deploy/postgres/init-tcs.sh` — idempotent `tc_owner`/`tc_migrator`/`tc_ingester`/`tc_query` bootstrap. Passwords are passed as `psql` variables and applied with `%L`; the migrator alone receives `tc_owner`, schema ownership/UTC are set, and applications do not receive the PostgreSQL superuser credentials.
- `deploy/kafka/init-topics.sh` — idempotent creation/configuration of `otlp-traces` and `otlp-traces.dlq`, each with 3 partitions, RF=1 and explicit `retention.ms`; Kafka itself has auto-create disabled and bounded CLI/broker heaps.
- `deploy/keycloak/tcs-realm.json` — realm `tcs`, realm role `tcs-reader`, and public Authorization Code + S256 `tcs-ui` client with exact localhost callback, silent-renew and logout URLs. It contains no users or credentials.
- `deploy/keycloak/init-users.sh` — required-environment-password initialization of enabled `demo`/`noaccess` users; idempotent `tcs.read` scope, `tcs-api` audience mapper, client optional-scope attachment and realm-role scope gate. Only `demo` receives `tcs-reader`; the script removes that role from `noaccess` if present.
- `.env.example` — documented `replace-with-*` password placeholders and non-secret defaults only.
- `.dockerignore` — excludes VCS/IDE data, secrets, `target`, `node_modules` and unrelated projects from image contexts.
- `.gitignore` — adds root `.env` exclusions while keeping `.env.example` trackable.
- `deploy/demo/verify/test_compose_contract.py` — L-07 static contract described above.

No `opentelemetry-demo` business source/module, `tc-ui`, README, knowledge base, Phase 7-1…7-6 artifact, or commit was changed/created by this packet.

## Internal-JWKS decision

`query-api` keeps `OIDC_ISSUER=http://localhost:9080/realms/tcs`, sets `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWK_SET_URI=http://keycloak:8080/realms/tcs/protocol/openid-connect/certs`, and requires audience `tcs-api`. Inspection of the actual Spring Boot **4.1.3** `JwtDecoderConfiguration` source and bytecode confirms that the explicit `jwk-set-uri` path constructs `NimbusJwtDecoder.withJwkSetUri(...)` directly (no public container-side discovery), while `getValidator()` still installs `JwtIssuerValidator` for the public `issuer-uri`, the configured audience validator, and default timestamp validators. Therefore **no production startup/token-validation correction was needed and no Java code was changed**. Live Keycloak token verification remains listed below.

## Static, syntax and narrow image verification

- `docker compose --profile verify config --quiet` with `COMPOSE_DISABLE_ENV_FILE=1` and synthetic required environment values → **exit 0**.
- `bash -n deploy/kafka/init-topics.sh deploy/keycloak/init-users.sh` and `sh -n deploy/postgres/init-tcs.sh` → **exit 0**.
- `python3 -m json.tool deploy/keycloak/tcs-realm.json` → **exit 0**; `git diff --check` → **exit 0**. Generated Python bytecode was removed.
- `docker manifest inspect` confirmed `quay.io/keycloak/keycloak:26.4.7` and `maven:3.9.11-eclipse-temurin-25`; PostgreSQL remains pinned to `18.7` and Kafka to `4.2.2`.
- Representative clean multi-stage build: `docker compose build migrator idp-service` with environment interpolation placeholders → **success in 33.5 s**, producing `tcs-schema-migrator:local` and `tcs-idp-service:local`. Build contexts excluded local `target` output; both the starter/parent installation and both actual Boot jar layouts succeeded.
- Image inspection confirmed both images use `10001:10001` and `java -jar /app/application.jar`; the runtime contains `wget` for health checks.
- Isolated image smoke (not the stack): ran only `tcs-idp-service:local` with `--network none` and `TCS_TRACING_ENABLED=false`; actuator returned `{"groups":["liveness","readiness"],"status":"UP"}`. The temporary container was removed and no smoke container remains.

## Remaining live dependencies / not claimed

- The **full stack was not started**. Consequently, live PostgreSQL bootstrap, migrator exit 0/first partitions, Kafka topic/RF/retention inspection, Keycloak realm import and init-script idempotence, browser Authorization Code flow, role-gated demo/noaccess tokens, internal JWKS retrieval, and HTTP 200/401/403 behavior remain for live verification.
- Only the two representative images above were built. `ingester`, `query-api`, `account-service`, `audit-service`, and the existing unchanged `tc-ui` image still require their packet/build acceptance; no live ingestion/query or distributed business flow is claimed.
- `tcs-load-generator:local` and `tcs-demo-verifier:local` are intentional image placeholders with explicit exit-64 commands. Their in-flight implementations must supply the images and replace those commands before a real full-stack run.
- No three-run smoke, outage/DLQ/load/Playwright acceptance, or other Phase 7-1…7-6 result is claimed.
