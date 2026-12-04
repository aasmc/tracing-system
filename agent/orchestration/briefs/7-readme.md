# Brief 7-readme — complete project/demo running guide

## Deliverables

Write root `README.md` and `opentelemetry-demo/README.md` after the live stack contracts and commands are known. The root README is the single full-stack entry point; demo README focuses on the three business modules and links back. Update `CLAUDE.md` commands and design 03 where needed to match reality.

## Required content

1. Architecture diagram and exactly three business services/call graph; T1/T2/T3 correlation via session/code hashes, additional searchable/non-indexed annotations and no-secret policy.
2. Prerequisites (Docker sufficient for runtime), recommended 4 CPU/8 GiB/10 GiB disk, required loopback ports and nested demo repository layout/compatible commit.
3. `.env.example` setup without committing real secrets; `docker compose up --build` cold start, health status, migrator/topic/Keycloak jobs exit 0, expected startup order.
4. UI `http://localhost:8080`, Keycloak demo/noaccess sign-in using the user's chosen env values, and a guided journey: copy generated session id, search `idp.auth_session_id`, open `idp.login`, three timeline bars, T1/T2/T3, deep-linked span details, `otp.attempt` stored but not indexed.
5. Business generator configuration/defaults/scenario mix, logs/counters/session ids, finite run, pause/resume/stop and graceful shutdown. No production benchmark claim.
6. API examples: real Keycloak token for reader/noaccess, query operation and expected 200/401/403; explain business tokens ≠ OIDC tokens.
7. Verified smoke/real Playwright/DLQ/PostgreSQL outage/five-minute-load commands with cleanup traps; expected evidence and troubleshooting.
8. Development: install TCS starter **and parent**, TCS `mvn verify`, demo `./mvnw verify`, UI generate/typecheck/37 unit/6 Chromium/Lighthouse/build commands. Update counts only from final accepted reports.
9. PostgreSQL/Kafka/DLQ inspection without exposing superuser credentials; logs/health/metrics; common port/auth/startup/resource failures.
10. Security/demo limitations, synthetic data, in-memory state/restarts, retention, no Docker socket, `down` vs `down -v`, cleanup of generated artifacts.

## Rules

Document only commands and credentials flow that actually exist; clearly mark anything not verified. Keep secrets out of git. Do not mark 7-0 accepted, edit KB, commit or start existing 7-1…7-6. Write `agent/orchestration/reports/7-readme.md` with files and command verification references.
