# OS Phase 5 — DONE

Task 5.1 реализован: rules/widgets перенесены в `tc-settings-v1`, production revision repository удалён,
ingester получает полный revision-free PIT snapshot на каждый batch. Полный Maven verify зелёный.

## Реализация

- `SettingsDocuments` хранит rule/widget и все критерии одним документом: исходный порядок массива и `position`,
  enabled, domain version, `created_at/updated_at` как ISO-8601 с наносекундами. Существующий mapping достаточен.
- `OpenSearchSettingsStore` использует deterministic IDs `important_rule:<uuid>` и `analytics_widget:<uuid>`.
  Create выполняется только через `_create`; duplicate HTTP 409 становится `DuplicateKeyException`, REST — 409
  `SETTINGS_VERSION_CONFLICT`. Update/delete делают realtime GET, отдельно сверяют domain version и пишут CAS
  `if_seq_no/if_primary_term`; stale/missing возвращают `false` по прежнему контракту репозитория.
- Все успешные mutations используют `refresh=wait_for` и `wait_for_active_shards=1`. Transport/HTTP storage
  failures не преобразуются в version conflict. `index_not_found_exception` отличается от missing document 404.
- Full-list читает bounded `search_after` страницы до 100 документов в одном PIT. Rules сортируются `name,id`,
  widgets — `position,id`; уникальный id является последним sort key. Mutation между страницами видна только
  следующему snapshot, PIT закрывается через try-with-resources.
- `ImportantRulesCache` больше не хранит revision или прежний snapshot: каждый вызов загружает полный список,
  фильтрует disabled rules и создаёт неизменяемый `ImportantRulesSnapshot` без revision. Ошибка чтения пробрасывается.
- `RuntimeSettingsRevisionRepository` и JDBC implementation удалены; `ImportantRuleSettingsService` не вызывает
  `increment()`. Settings services не открывают фиктивную JDBC-транзакцию вокруг OpenSearch. Replacement revision
  document отсутствует.
- Query/ingester регистрируют только OpenSearch settings adapters. Operation projection/work requests/partitions
  остаются JDBC до Phase6. `tc-opensearch` не использует Spring JDBC. Retention старых matches не пересчитывается.

## Изменённые файлы

- `tc-opensearch/src/main/java/.../settings/`: `ImportantRulesSnapshotStrategy`, `SettingsDocuments`,
  `OpenSearchSettingsStore`, `OpenSearchImportantRuleRepository`, `OpenSearchAnalyticsWidgetRepository`.
- `tc-opensearch/src/test/java/.../settings/OpenSearchSettingsRepositoriesIT.java` — новый focused IT.
- `tc-ingester/src/main/java/.../`: `IngesterConfiguration`, `important/ImportantRulesCache`,
  `important/ImportantRulesSnapshot`.
- `tc-ingester/src/test/java/.../`: `ImportantRulesFixture`, `ImportantTraceIngestIT`, `ImportantBackfillIT`,
  `ImportantBackfillPagingIT`, `ImportantRetentionIT`, `IngesterOpenSearchCleanupExtension`,
  `important/ImportantRulesCacheTest`.
- `tc-persistence/src/test/java/.../SettingsRepositoriesIT.java`; удалены production
  `RuntimeSettingsRevisionRepository.java` и `JdbcRuntimeSettingsRevisionRepository.java`.
- `tc-query-api/src/main/java/.../`: `ImportantRuleSettingsService`, `AnalyticsSettingsService`,
  `OpenSearchAdaptersConfiguration`, `PersistenceAdaptersConfiguration`, `QueryApiExceptionHandler`.
- `tc-query-api/src/test/java/.../`: `SettingsServicesIT`, `SettingsControllerIT`, `StorageContractIT`,
  `OpenSearchFixtureCleanupExtension`.

## CAS/cache proof

- `OpenSearchSettingsRepositoriesIT` 6/6: single-document round-trip, наносекунды и точный порядок критериев,
  duplicate create, stale/missing update/delete, два реальных concurrent writers и update/delete race — ровно один
  успешный CAS. Следующий list сразу видит create/update/delete.
- Отдельные сценарии доказывают проброс transport IOException и missing-index storage failure без маскировки под
  stale version. Mutation после первой `search_after` страницы не изменяет текущий PIT snapshot, realtime GET уже
  видит новую domain version.
- `ImportantRulesCacheTest` 3/3: каждый batch перечитывает правила без revision, disabled исключены, ошибка чтения
  не заменяется прежним/пустым snapshot.
- Shared `SettingsRepositoriesIT`, `SettingsServicesIT`, `SettingsControllerIT` прошли на production wiring;
  reader/admin authorization сохранена. `StorageContractIT` 5/5 подтверждает exact golden CRUD timestamps/criteria.
- `ImportantTraceIngestIT`, `ImportantBackfillIT`, `ImportantBackfillPagingIT`, `ImportantRetentionIT` прошли:
  ingester видит enable/disable/update/delete, paging перезапускает изменённую domain version, старый expiry не
  пересчитывается.

## Проверка

- TDD red: первый focused reactor запуск не скомпилировался из-за отсутствующих OpenSearch repository классов.
- `mvn -pl tc-opensearch -am -Dit.test=OpenSearchSettingsRepositoriesIT -Dfailsafe.failIfNoSpecifiedTests=false -DfailIfNoTests=false verify` — **BUILD SUCCESS**, focused 6/6.
- `mvn -pl tc-ingester,tc-query-api,tc-opensearch -am -Dit.test=SettingsRepositoriesIT,OpenSearchSettingsRepositoriesIT,SettingsServicesIT,SettingsControllerIT -Dfailsafe.failIfNoSpecifiedTests=false -DfailIfNoTests=false verify` — **BUILD SUCCESS**.
- `mvn -pl tc-ingester,tc-query-api -am -Dit.test=StorageContractIT,ImportantTraceIngestIT,ImportantBackfillIT,ImportantBackfillPagingIT,ImportantRetentionIT -Dfailsafe.failIfNoSpecifiedTests=false -DfailIfNoTests=false verify` — **BUILD SUCCESS**.
- `mvn verify -pl tc-ingester,tc-query-api,tc-opensearch -am` — **BUILD SUCCESS**, 7:35.
  **588 tests**, 0 failures/errors/skipped по свежим XML: domain 173, test-infra 12, persistence 63,
  opensearch 88, starter 38, ingester 85, query-api 129; schema-changelog 0. JaCoCo checks включены и прошли.
- `mvn -pl tc-ingester,tc-query-api,tc-opensearch -am spotless:check` — **BUILD SUCCESS**; `git diff --check` чист.

## Отклонения и границы

- Legacy SQL-таблица `tc.runtime_settings_revision` и её changelog/grants оставлены: PostgreSQL data migration
  запрещена. Код и production wiring её больше не используют. Тест явно фиксирует, что JDBC rollback не откатывает
  уже подтверждённую OpenSearch mutation.
- Нагрузки, HA, sharding, Compose/demo, dual write и PostgreSQL data migration не выполнялись. План, STATE, README
  и база знаний не изменялись; commit нет.
