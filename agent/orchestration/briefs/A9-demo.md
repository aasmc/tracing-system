# Brief A9-demo — live analytics/important demo and retention acceptance

## Goal

Implement the demo/runtime portion of stage 9 of `agent/design-v2/10-analytics-and-important-traces-plan.md` on accepted A1–A8. A clean clone must start with useful nonzero analytics, configurable windows and important successful/error traces. Add real Keycloak/UI/API verification and the deferred shortened-retention E2E. Do not write the broad README/KB yet; a separate docs packet follows.

## Scope

1. Read plan stages 8–10, A2 admin/security/options, A3 retention/backfill, A5 projection readiness and A6/A8 APIs/UI. Inspect existing Compose, `start-demo.sh`, demo generator, verifier and live scripts. Preserve the current interactive stand and do not run destructive cleanup against its default project/data. Isolated test projects may clean up only their own resources using existing run-live traps.
2. Add an idempotent one-shot `demo-settings-init` using the real admin Keycloak JWT and admin API. Seed exactly useful generalized settings, without production Java hardcoding:
   - all traces (`TRACES`, no criteria);
   - traces with `client_id=bookstore-web`;
   - all operations (`OPERATIONS`, `definitionName=null`);
   - `idp.login` operations filtered by `client_id=bookstore-web`;
   - traces grouped by `client_id`.
   Create important rules over already indexed attributes so generated successful and error traces become important (for example selected synthetic user IDs after inspecting actual generator scenarios). Use a demonstrable important retention, default 24h. Repeated job execution must not duplicate settings or create version conflicts; identify seed settings deterministically.
3. Ensure settings initialization observes currently indexed keys/definitions and has bounded retries while first data arrives. Do not bypass validation via SQL. Add `ADMIN_USER_PASSWORD` only through the existing public demo env wiring. Update Compose contracts for job ordering and health/exit status.
4. Update `start-demo.sh` to include `demo-settings-init`, wait for operation projection and nonzero seeded analytics/important readiness with bounded timeout, print `demo/demo`, `admin/admin`, dashboard `/`, important `/important`, settings `/settings`, and direct search guidance. Keep the stack/load generator running after success and preserve `.env.local` override behavior. Existing repeatability must remain safe.
5. Extend the real verifier/live browser tests as needed to prove with real services and Keycloak:
   - admin immediately sees nonzero total and `client_id=bookstore-web` trace counts;
   - all-operation and three-trace `idp.login` operation counts are correct;
   - selecting 1m/5m/1h updates URL and `from/to`; direct window above max returns 400;
   - admin can create a generic widget without rebuild; demo cannot mutate settings;
   - important stats include success/error, errorsOnly and waterfall/timeline drill-down work with authoritative badges/expiry/partial;
   - actual runtime widget/rule data survive UI refresh and match API responses.
6. Add the stage-8 deferred E2E using an isolated shortened-retention Compose profile/project and synthetic timestamps/clock controls supported by production configuration: important trace survives ordinary retention and remains searchable/readable in UI/API, then disappears exactly after important expiry; ordinary trace expires normally. Do not weaken production validation or use a UI-only mock as evidence. Reuse existing real retention infrastructure where possible; clearly record actual time controls and evidence. Do not leave the isolated stack running.
7. Add/update Python contract/verifier tests and real integration coverage for any new runtime config. No production failover/benchmark scope. Do not add special important-classification code to business microservices: rules must use the general indexed-attribute mechanism.

## Verification

- Run relevant UI/API/build/unit tests if affected, all Python contract/verifier tests and shell syntax.
- Run full backend `tcs-v2/mvn verify` after runtime changes and real `./start-demo.sh`; leave the interactive stand running and healthy.
- Run isolated live browser/API and shortened-retention checks; save concise evidence paths/results in `agent/orchestration/reports/A9-demo.md`.
- Do not commit, mark plan checkboxes, or update README/KB. Return DONE/BLOCKED, files, exact live results, evidence and deviations.
