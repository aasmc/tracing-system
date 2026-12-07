# A9-docs — DONE

Base: `77ec5d1`; documentation completed on HEAD `b6f3397` (the second SchedulerIT fix was committed separately). Production code, tests, plan checkboxes and `docs/knowledge-base/index.html` were not changed by this documentation task.

## Changed files

- `README.md`
  - Added admin/reader/noaccess behavior and exact public demo credentials (`admin/admin`, `demo/demo`).
  - Replaced the old search-first journey with the actual `/`, `/search`, `/important`, `/settings` routes.
  - Documented the five generic seed widgets and two PT24H important rules, 15-second refresh, URL windows, stale-data-on-error behavior and runtime settings without rebuild.
  - Documented ordinary/important default, preset and maximum windows; scalar/group result semantics; `dataAsOf` and eventually consistent operation projection.
  - Documented AND/OR classification, live-window backfill, first-received-at expiry, late spans, ordinary vs important expiry, cleanup and `partial=true` operations.
  - Added analytics/settings/important API endpoints and 400/401/403/404/409/503 behavior.
  - Added `demo-settings-init` readiness and exact isolated analytics/retention runner commands, evidence files and scoped cleanup.
  - Updated current static/UI test counts, diagnostics, retention/security notes and A9 evidence links.
- `opentelemetry-demo/README.md`
  - Explained how generated users, `client_id=bookstore-web`, isolated custom-client workflows and the real downstream error feed generic widgets/rules without business-service classification.
  - Documented all real-browser runners and the difference between isolated cleanup and the persistent interactive stack.
  - Replaced one-hour-only storage wording with ordinary plus important retention.
- `agent/README.md`, `agent/design-v2/README.md`
  - Removed stale on-request-only operation linking and one-hour-only storage summaries.
  - Added the persisted operation projection, analytics and separate important retention to current v2 overviews.

## Verification

- Parsed all local Markdown links in the four changed files: **20 checked, 0 missing**.
- `git diff --check`: PASS.
- `bash -n start-demo.sh deploy/demo/analytics/run-analytics.sh deploy/demo/retention/run-important-retention.sh`: PASS.
- Searched changed README files for stale on-request linking, GET-only, one-hour-only and duplicated settings-init wording: no matches.
- Checked actual OpenAPI response fields, `application.yaml` windows, seed definitions, routes and shell runners before documenting them. No response fields or commands were inferred from the plan alone.

Maven/UI/live suites were not rerun for this documentation-only change. Their accepted A9 results remain recorded in `A9-demo.md`, `A9-infra-review.md` and `A9-browser-review.md`.
