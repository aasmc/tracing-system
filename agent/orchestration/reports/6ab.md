# Report 6ab — Phase 6 steps a+b: tc-ui scaffold, routes, API client and MSW model

**Status:** DONE

## What exists now

- **Standalone project:** `tcs-v2/tc-ui` is an npm project, not a Maven module. `package.json` has exact direct dependency versions and scripts for dev, deterministic API generation, typecheck, build and Vitest; `package-lock.json` pins the full tree.
- **Pinned stack:** React/React DOM 19.1.1, TypeScript 5.9.2, Vite 7.1.3, React Router DOM 7.8.2, TanStack React Query 5.85.5, `oidc-client-ts` 3.3.0, `openapi-typescript` 7.9.1, `openapi-fetch` 0.14.0. Test-packet dependencies are installed but no U-tests were added: Vitest 3.2.4, Testing Library (`dom` 10.4.1, `react` 16.3.0, `jest-dom` 6.9.1, `user-event` 14.6.1), MSW 2.10.5, Playwright 1.55.0, jsdom 26.1.0.
- **Application shell:** `src/main.tsx`, `src/App.tsx` and `src/components/AppLayout.tsx` wire runtime config → AuthProvider → API provider → QueryClientProvider → BrowserRouter; routes are `/`, `/traces/:traceId?span=` and `/operations/:definition?key=&value=`, plus an accessible not-found page.
- **Auth/config:** `src/config/runtime.tsx` loads and validates `/config.json` without build-time production values; `public/config.json` contains local development settings only. `src/auth/AuthProvider.tsx` implements OIDC Authorization Code + PKCE, session storage, callback and silent-renew endpoints, automatic renewal, login/logout and return-to-path handling. No production secrets are present.
- **Generated API + dynamic criteria:** `src/api/client.tsx` exports generated schema types, bearer-authenticated typed methods for all seven REST endpoints, `ApiError`/ProblemDetail handling, search warnings and `serializeSearchQuery`. The helper explicitly appends repeated `attr.<key>=<value>` pairs through openapi-fetch's `querySerializer`; dynamic keys are not misrepresented as generated OpenAPI parameters. Generated `src/api/generated/tc-query-api.ts` comes only from the committed canonical YAML and is gitignored.
- **Search:** `src/pages/SearchPage.tsx`, `IdSearchBox.tsx`, `AttributeCriteriaForm.tsx`, `TraceResultsTable.tsx` and `OperationSearchForm.tsx` implement 32/16-hex detection, zero/one/many span matches, key autocomplete, removable/repeated attribute rows, UTC time bounds, keyset “load more”, Warning display, result summaries and definition/key/value operation discovery.
- **Trace view:** `src/pages/TracePage.tsx`, `TraceHeader.tsx`, `BusinessOperationChips.tsx`, `Waterfall.tsx` and `SpanDetailsDrawer.tsx` implement summary/rootless/truncated states, parent-derived tree depth, collapsible virtualized rows, relative timing bars, selected-span URL state, business-operation chips and a native modal drawer with typed attributes, events, links, resource and scope. Native dialog behavior provides focus containment, Escape and focus restoration; controls have stable Russian accessible names.
- **Operation view:** `src/pages/OperationPage.tsx`, `OperationHeader.tsx` and `OperationTimeline.tsx` implement empty/error/loading states, primary values, duration/error/truncation banners, shared-axis trace bars, error marks and linking-value tags linked back to spans.
- **Presentation/errors:** `src/styles.css` is a responsive technical UI without a component framework, with semantic landmarks, skip link and visible focus. `src/components/ErrorNotice.tsx` has dedicated 403 and 503 structures; 503 advises adding a criterion or narrowing the range. Russian copy is used except stable technical terms.
- **MSW/R-shaped model:** `src/test/msw/fixtures.ts` provides deterministic `createLoginScenario` with unique IDs/values, three linked traces, resources, string/int/bool attributes, events, links, typed scopes, 0/1/n span matches, first/second/empty search pages, keys, definitions, empty/truncated operations, rootless/truncated traces and ProblemDetails. `handlers.ts` covers all seven endpoints, exact repeated-criterion AND matching, duplicate elimination, descending trace-ID cursor paging, retention/limit warnings and 400/403/404/503 variants. `server.ts` exports the reusable node server.
- **Delivery:** multi-stage `Dockerfile` builds with Node and serves `dist` from nginx; `nginx.conf` uses `try_files $uri $uri/ /index.html` and no-store `/config.json`; `docker/40-runtime-config.sh` safely injects `API_BASE_URL`, `OIDC_ISSUER` and `OIDC_CLIENT_ID` through `jq` at container start. `.dockerignore` and `.gitignore` exclude dependencies, builds, coverage/test output, logs and generated API output.
- No backend production file, knowledge-base page, existing orchestration state/brief or Phase 7 code was changed; no commit was created.

## Verification

- Environment: `node --version` → **v24.14.0**; `npm --version` → **11.9.0**.
- `npm install --no-audit --no-fund` → success, 248 packages; exact direct versions written and lockfile created.
- `npm run generate-api` → success from `../tc-query-api/src/main/resources/openapi/tc-query-api.openapi.yaml` with openapi-typescript 7.9.1. Repeating generation preserved SHA-256 **42f76d9cd46dd0ef3d4ba8e5ae92873b1720984634287d5d8b49300ee41ab0d6**, confirming deterministic output.
- `npm run typecheck` → success (`tsc --noEmit`, strict/no-unused checks). No lint script was configured.
- `npm run build` → success; prebuild regenerated the client, TypeScript passed, Vite 7.1.3 transformed 108 modules and built in 504 ms.
- Bundle output: HTML **571 B** (Vite gzip **0.38 kB**), CSS **16,526 B** (gzip **4.33 kB**), JS **363,982 B** (gzip **109.87 kB**), JS source map **1,735,267 B**. These are observed build sizes only, not a final bundle-budget claim.
- `npm ci --dry-run --no-audit --no-fund` → success; lockfile is consistent. `npm ls --depth=0` → all pinned direct dependencies present.
- `sh -n docker/40-runtime-config.sh` → success. Local nginx/Docker syntax or container execution was not available (`nginx` binary not installed), so no nginx runtime success is claimed.
- `git check-ignore -v ...` → `node_modules`, `dist` and `src/api/generated/tc-query-api.ts` are ignored; untracked-file status lists only intended source/config/lock/delivery files. No `*.test.*`/`*.spec.*` files exist and U-tests, Lighthouse and final gzip gate were intentionally not run.

## Deviations from the brief / design

- None. The canonical OpenAPI schemas do not declare nullable fields although actual R responses contain JSON `null` (for example `nextCursor`, operation bounds, root fields and resource/scope fields). Fixtures preserve those actual shapes with explicit `as unknown as …` test-model casts; production UI handles nulls at runtime, and backend/OpenAPI production code was left untouched as required.

## Follow-ups for the orchestrator

- Next packet can add Vitest/Testing Library configuration and U assertions directly on the exported fixtures/factories and `createHandlers`; unique scenarios and cursor/warning/error behavior are already expressible.
- Run the Docker/nginx image smoke in an environment with Docker or nginx, and measure Lighthouse/final bundle budgets only at the final gate.
- Consider correcting OpenAPI nullability in a separately authorized backend contract change to remove the fixture-only double casts.
