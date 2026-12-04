# Brief 7-kb — full demo and Compose knowledge-base update

Update only `docs/knowledge-base/index.html` after Phase 7-0 ACCEPT, per the project skill and actual code/reports.

## Content

- Overview: full live demo and real external Keycloak UI journey now work; only remaining compatibility/retention/failover/benchmark/deployment items are future.
- Add a dedicated demo section with exactly three services and animated T1/T2/T3 flows: IdP → account → audit, IdP → audit; real starter/W3C propagation, typed/searchable annotations, session/code-hash correlation, atomic second factor/client binding and no secrets.
- Add full Compose topology: PostgreSQL roles/migrator, Kafka topics/DLQ, ingester, query-api, Keycloak, all three business services, UI, generator and verifier. Show health/dependency gates and loopback-only entry points.
- Explain the stdlib business-load generator scenarios/bounds and live UI journey: real Keycloak login, search, three timeline bars, traces/drawer, non-indexed otp.attempt. No MSW claim.
- Record final accepted evidence: three cold runs, 300/300 operations each, DLQ continuation, PostgreSQL recovery/no duplicates, unions 769/771/769 with zero secret matches, stable source trees, demo 27/27, generator 17/17, verifier 14/14, TCS 365 tests, UI 37+6, Lighthouse 100/100/100. Clearly distinguish this from the future profile-M benchmark.
- Link the root `README.md` as the full run guide and nested demo SHA `62332b809729d8731dd8bdc41658a2df7309fe07`. Footer placeholder `PHASE7_COMMIT` for the orchestrator to replace with the root code commit hash.

Keep Russian single-file design, autonomous visible-only loops, hidden pause, reduced motion and responsive accessibility. Verify real Chromium desktop/mobile, all anchors/flows, zero JS errors/overflow. Do not edit other files, commit or start Phase 7-1…7-6.
