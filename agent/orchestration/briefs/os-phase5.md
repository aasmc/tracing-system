# Brief OS Phase 5 — settings and important-rules cache (MVP)

## Goal

Implement Task 5.1 of `agent/design-v2/11-opensearch-migration-plan.md`: important rules and analytics widgets as single OpenSearch documents with CAS, and a consistent revision-free `ImportantRulesCache`. Preserve settings REST/optimistic-version semantics and existing important retention behavior. One node/one primary shard/zero replicas; small functional datasets only. No load/HA/sharding, dual write or PostgreSQL data migration.

## Baseline and constraints

- Phase 0 `adf77a5`, Phase 1 `5ff33d2`, Phase 2 `0734271`, Phase 3 `a4fa19c`, Phase 4 `0142262`. Ordinary/important data is OpenSearch; operation projection remains JDBC until Phase 6.
- Follow ADR-OS-10 and existing `SettingsRepositoriesIT`, `SettingsServicesIT`, `SettingsControllerIT`, `ImportantRuleSettingsService`, `ImportantRulesCache`, `RuntimeSettingsRevisionRepository` and golden settings CRUD.
- **Document all new production code** in Russian, especially CAS/version mapping and cache snapshot behavior. No FQDN. Production `tc-opensearch` must remain free of Spring JDBC.

## Scope

1. Implement `OpenSearchImportantRuleRepository`, `OpenSearchAnalyticsWidgetRepository`, `ImportantRulesSnapshotStrategy` and focused settings ITs. Store rule/widget plus all criteria in one document with exact ordering, enabled state, timestamps and domain version. Use the versioned `tc-settings-v1` mapping; extend it only if a required existing field is missing, with corresponding schema tests.
2. Create only via deterministic `create`. Update/delete use realtime GET `_seq_no/_primary_term` CAS **and** the current domain version. Duplicate IDs and stale update/delete become existing 409/version errors; missing resources remain 404; transport/storage failures never masquerade as version conflicts. Successful mutations use `refresh=wait_for` so a following list sees them.
3. Remove `RuntimeSettingsRevisionRepository` and `increment()` from `ImportantRuleSettingsService`. Do not add a replacement non-atomic revision document. Preserve widget/rule isolation and the rule that retention edits never recalculate existing important expiry.
4. Replace the cache revision strategy with a consistent full-list OpenSearch snapshot on each ingest batch. Use a bounded PIT/search_after if needed, exact criteria order and no stale revision shortcut. The number of rules is small, but correctness and bounded behavior must be explicit. No PIT is required for realtime single-document settings GET/CAS.
5. Update query and ingester wiring to the OpenSearch settings adapters while leaving operation projection for Phase 6. Test concurrent update/delete, duplicate create, list refresh, mutation during cache load, ingester reads, reader/admin authorization and exact golden CRUD timestamps/criteria.
6. Run shared `SettingsRepositoriesIT`, `SettingsServicesIT`, `SettingsControllerIT` and full golden `StorageContractIT` against OpenSearch settings. Existing JDBC repository tests may remain in their own context; production must not register both implementations for the same port.

## Verification and report

- TDD focused red→green; no load. Run Spotless, `mvn verify -pl tc-ingester,tc-query-api,tc-opensearch -am` and `git diff --check`.
- Do not edit plan/STATE/README/KB and do not commit. Write `agent/orchestration/reports/os-phase5.md`: DONE/BLOCKED, files, exact tests, CAS/cache proof and deviations, under ~100 lines.

Return DONE/BLOCKED, changed files, verification and blockers.
