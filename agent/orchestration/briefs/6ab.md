# Brief 6ab — Phase 6 steps a+b: tc-ui scaffold, routes, API client and MSW model

## Goal

Create the standalone `tc-ui` npm project (not a Maven module) and its real route/component/API/auth structure according to design 03 §6. No U-test implementation packet yet.

## Scope

1. **Stack:** React 19, TypeScript 5, Vite, React Router, TanStack Query, oidc-client-ts Authorization Code + PKCE, openapi-typescript + openapi-fetch; Vitest + Testing Library, MSW and Playwright for the next packet. Pin via package-lock.json. No component framework.
2. **API generation:** `npm run generate-api` reads the committed `tc-query-api/src/main/resources/openapi/tc-query-api.openapi.yaml`; generated output is deterministic. Add a typed request helper for the `x-attr-criteria` extension/repeated query values rather than pretending OpenAPI generated a dynamic parameter.
3. **Routes/components:** `/`, `/traces/:traceId?span=`, `/operations/:definition?key=&value=` and component tree from 03 §6.2–§6.3. Create coherent real components for search, waterfall/drawer and operation timeline, using the API/auth clients; detailed U assertions come next.
4. **Auth/config:** AuthProvider, OIDC login/silent-renew structure, runtime `/config.json` (API base, issuer, client id), 403/503 presentation structure. No hardcoded production secrets.
5. **MSW test model:** handlers for all seven REST endpoints with reusable JSON fixtures matching the actual R-test response shapes (trace/resources/typed attrs/events/links, span 0/1/n, paged search/warnings, keys, definitions/operations, errors). Keep unique/paged behaviour expressible in U tests.
6. **Build/delivery:** Vite build, nginx SPA fallback (`try_files … /index.html`) and container-start config injection structure. Add appropriate `.gitignore`; no node_modules/dist/log artifacts in git.
7. **Design/accessibility baseline:** clean responsive technical UI, semantic controls/landmarks, visible focus, keyboard-usable drawer/forms, no external UI framework. Lighthouse and bundle budgets are measured in the final gate, not claimed now.

## Rules

- Read 03 §6, 06 UC-05…UC-10, canonical OpenAPI and R-test response shapes before writing.
- UI copy Russian unless a technical label is clearer in English; accessible names must be stable for tests.
- Do not change backend production code or start Phase 7.
- No U-tests yet; existing repo remains untouched apart from `tc-ui` and orchestration state/brief.

## Verification/report

- Run `npm run generate-api`, `npm run build`, and available static checks (`tsc`/lint if configured). Record Node/npm and bundle sizes without claiming the final gzip/Lighthouse gate.
- Write `agent/orchestration/reports/6ab.md` per template with structure, dependency versions, fixture/API decisions and exact verification. Return verbatim. Do not commit or update the knowledge base.
