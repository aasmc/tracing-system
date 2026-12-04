# Brief 7-infra — Phase 7-0 infrastructure and Compose contract

## Goal

Implement the root full-stack infrastructure independently of the in-flight demo API and UI. Start with L-07 static Compose tests red, then implement. Do not modify `opentelemetry-demo` business modules or `tc-ui`.

## Scope

1. Root `docker-compose.yml`, `.env.example`, `.dockerignore` and required `.gitignore` exclusions. `.env` itself must never be read/committed; only documented placeholders in `.env.example`.
2. Parameterized JVM Dockerfiles for TCS applications and the three demo modules. Builds must include/install the starter and its parent POM and use actual Boot jar classifiers/layout. No pre-existing local target dependency in a clean build.
3. PostgreSQL 18.7 role/schema bootstrap using password variables safely; Kafka 4.2.2 with auto-create off and init job for `otlp-traces`/`otlp-traces.dlq` (3 partitions, RF=1, explicit retention); migrator runs to exit 0 and creates first partitions.
4. Keycloak realm `tcs`: public `tcs-ui` Authorization Code+S256 client with exact localhost redirect/silent/logout URLs, `tcs.read` scope gated by `tcs-reader` role, demo/noaccess users initialized from required environment passwords, audience `tcs-api`. Public issuer localhost:9080; query-api uses explicit internal JWKS URL without weakening issuer validation. Add a focused startup/token validation correction only if Boot otherwise attempts container-side public discovery; test it.
5. Services/networks: postgres, kafka, kafka-init, migrator, ingester, query-api, keycloak, keycloak-init, idp/account/audit (placeholders build args matching the three modules), tc-ui, load-generator image placeholder, optional verifier profile. Correct health-gated dependency order and UTC/settings. Ingester concurrency 3; demo CORS only http://localhost:8080; no application uses DB superuser.
6. Publish only loopback UI 8080, query 8081, idp 8082, Keycloak 9080. Do not publish PostgreSQL/Kafka/ingester/account/audit. Health checks with deadlines; no Docker socket mounts. Compose-native bounded CPU/memory and reduced pools/JVM options per plan.
7. **L-07 test first:** `deploy/demo/verify/test_compose_contract.py` (stdlib + `docker compose config --format json`, no PyYAML dependency) proves exactly three `demo.role=business` services, required images/health/dependencies/ports/networks/security/no committed secrets. Run red before Compose, then green. Add shell syntax checks for scripts.
8. Do not start the full stack yet: demo artifacts are in flight. Build only narrowly targeted infrastructure/images if independently buildable; report anything awaiting demo. No README/KB/commit/Phase 7-1…7-6.

## Report

Write `agent/orchestration/reports/7-infra.md` with L-07 red/green evidence, files, internal-JWKS decision, image/static verification and remaining live dependencies. Return verbatim.
