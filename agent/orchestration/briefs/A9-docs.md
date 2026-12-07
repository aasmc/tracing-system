# Brief A9-docs — Russian user documentation for analytics and important traces

Update user-facing documentation for the completed A1–A9 functionality. Base commit `77ec5d1`. Do not change production code, tests, orchestration reports, plan checkboxes or `docs/knowledge-base/index.html` (owned by another agent).

Scope:
- Root `README.md`: admin/demo accounts, dashboard `/`, search `/search`, important `/important`, settings `/settings`; generalized widget/rule semantics; 1m/5m/15m/30m/1h defaults, default/max options and important windows; API endpoints and 400/403/409 behavior; operation projection/work queue eventual consistency/dataAsOf; important retention/backfill/expiry/partial; current demo-settings-init/readiness; links to live analytics and shortened-retention runners and evidence commands.
- `opentelemetry-demo/README.md`: how generated user/client/error scenarios feed widgets and important rules without special business-service classification; real browser checks and live scripts; default vs isolated cleanup.
- Other existing user guides only where statements became stale (operation linking on request, one-hour-only data, CORS GET-only, roles). Preserve Russian language and accurate commands. Do not revive excluded production failover/benchmark content.
- Read actual A2/A6 APIs, Compose/start-demo and A9 report/evidence; do not invent response fields. Include exact admin/admin and demo/demo only as public demo credentials.
- Write `agent/orchestration/reports/A9-docs.md` with changed files and link/command checks. No commit.
