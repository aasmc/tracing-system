# OpenSearch Task 8.1 acceptance — ACCEPT

**Verdict: ACCEPT.** Legacy JDBC/PostgreSQL is removed without data migration or dual write. Independent review is APPROVE (`os-phase8-code-review.md`), including the additional UI duration fix.

## Verified

- `tc-schema-changelog`, `tc-schema-migrator`, all JDBC adapters, partition SQL maintenance, DataSource/fallback/transactions, Liquibase and PostgreSQL Testcontainers are removed. `tc-opensearch-migrator` remains.
- Domain ports, rows/DTOs, routing adapters, OpenSearch implementations and shared testmodel/golden contracts are preserved. Demo E2E uses OpenSearch and the real three-service workflow.
- Full TCS: **513 tests**, demo **12/12**, Python **25/25**. Dependency tree has no PostgreSQL/JDBC/Liquibase/DataSource even in test scope. CI pre-pull uses OpenSearch.
- Fresh `./start-demo.sh` passes with healthy services and an exact three-trace important operation. Old PostgreSQL volumes/backups and `.env` were not changed or read.
- UI duration is computed from spans and displays milliseconds on operation timelines. Empty/zero-duration traces show `0 нс` without NaN. UI **74/74**, typecheck/build and independent focused **13/13** pass; live Chromium confirms real duration and millisecond axis.
- Non-obvious production/config code is documented; no new FQDN.

## Limits

- `spring-tx` remains only for data-access exception contracts, not transaction management.
- README/design docs/KB still contain historical PostgreSQL references and are updated separately in Task 8.2.
- HA, sharding, heavy load and snapshot restore are not evaluated or claimed.

**Blockers:** none.
