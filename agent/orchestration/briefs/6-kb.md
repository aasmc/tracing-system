# Brief 6-kb — refresh knowledge base after Phase 6 acceptance

Update only `docs/knowledge-base/index.html` according to the knowledge-base skill and actual tc-ui code.

## Content

- Overview: the web UI is now real; remove its «запланировано» status. Only Phase 7 operational/E2E/performance/deployment work remains future where relevant.
- Add a top-level **tc-ui** section (standalone npm project, not Maven): purpose, stack/pinned architecture, runtime `/config.json`, generated client + dynamic `x-attr-criteria`, AuthProvider OIDC PKCE/silent renew, routes and major components.
- Add autonomous dynamic flows for: search/id detection/repeated attributes → cursor pages; trace → virtualized parent-depth waterfall → deep-linked accessible drawer; trace → operation timeline → linked span; OIDC/error handling including 403/503. Use actual code, not idealized paths.
- Explain MSW/R-shaped fixtures and that browser tests use the unchanged App; do not claim an external IdP E2E. Record the real gates after all review corrections: 37 Vitest, 6 Chromium tests/journeys, Lighthouse 100 with deterministic readiness on three states, 114,573 B runtime JS+CSS gzip, Docker/nginx SPA/config smoke.
- Update tc-query-api OpenAPI text with the actual nullable unions and UI client regeneration without casts if not already present.
- Preserve all earlier Phase 4/5 and storage contracts. Keep autonomous visible-only animation, hidden pause, reduced motion, active nav and responsive accessibility.

Footer: 3 December 2026, placeholder `PHASE6_COMMIT`. Verify real Chromium desktop/mobile, all anchors, autoplay/full loops, offscreen/hidden pauses, reduced motion, no JS errors/overflow. Do not edit other files, commit or start Phase 7.
