# OpenSearch MVP Phase 7 acceptance — ACCEPT

**Verdict: ACCEPT.** Tasks 7.1–7.2 are complete in the functional MVP scope. Independent review is APPROVE (`os-phase7-review.md`). Reports, deployment code and build/live/UI evidence were checked without new load.

## Verified

- One bounded OpenSearch 3.10.1 node, dedicated empty volume, healthcheck and successful migrator before ingester/query. Demo security is explicitly not production TLS/RBAC.
- Production runtime starts without PostgreSQL/DataSource. Legacy volumes were not read, migrated or deleted.
- Full reactor: **647 tests**; UI **71/71**, typecheck/build; Python **25/25**. Live L-08…L-12 passes with real Chromium, DLQ, pause/recovery, exact identities and zero secret matches.
- Readiness now proves a concrete important operation instead of nonzero stats: exact three important traces, metadata, `partial=false`, expiry and linking. This removes the observed first-run flicker. Browser opens all three timeline bars and deep-linked spans.
- Independent analytics counts match, ordinary retention expires exactly, important survives ordinary expiry as partial and is cleaned after its own expiry.
- Isolated resources are cleaned; final interactive stack is healthy and intentionally left running. HA, sharding, heavy load, production sizing and snapshot restore are not claimed.
- Non-obvious production/config paths are documented; no new FQDN.

## Limits

- Legacy JDBC modules/classes remain for Phase 8 removal, but production runtime does not register or require them.
- `check-acceptance.sh` steps were executed separately; the wrapper itself was only syntax-checked.
- npm reported existing dependency vulnerabilities (21 moderate, 15 high, 2 critical); no audit fix was performed and dependency security is not claimed.
- Full/live evidence was reviewed from preserved runs, not repeated during acceptance.

**Blockers:** none.
