# Задание 3d-qry — шаг d фазы 3 (сторона query): реализации, A-08…A-12 зелёные

## Цель

`TraceAssembler`, `AttributeSearch`, `BusinessOperationService` и кодек `Cursor` реализованы; A-08…A-12 все проходят; модель grant проверена (роль `tc_query`); stubs удалены.

## Область работ

- Реализовать в `tcs-v2/tc-query-api`:
  - `TraceAssembler` — собирать `TraceView` из `TraceReader` + `TraceSummaryRepository`; truncation на `max-spans-per-trace` по вашему контракту A-08.
  - `AttributeSearch` — `parseCriteria` (clamping с warnings, dedup, limits, error codes), `search` через `AttributeSearchRepository` (перегрузки first-page/next-page), `attributeKeys` через `AttributeKeyRepository` с настроенным cache TTL (проверить 03 §4 для требования keys-cache; если это область фазы 5, отметить и сохранить pass-through).
  - `Cursor` — непрозрачный round trip `encode`/`parse`; tampered input → `INVALID_CURSOR`.
  - `BusinessOperationService` — definitions с `seenInWindow`, operation по value и по trace через `OperationLinker` над `TraceAttributeLinks`; флаги truncation; error codes по A-10.
- **Модель ролей**: переключить query ITs на выполнение как `tc_query` — `TestRoles`/`RoleSwitchingDataSource` теперь в main `tc-test-infra` (`ru.aasmc.tracing.testinfra`); повторить способ их подключения в tc-persistence ITs (fixtures, которые пишут, переключаются на `asIngester`, reads выполняются как query). Обновить `QueryApiIT`.
- **Производственная wiring**: заменить использование `PersistenceAdaptersTestConfiguration` правильным производственным component scanning (base packages в приложении или явная configuration), чтобы app context и test context использовали одну wiring; затем удалить `StubServices`.
- **Config**: связывать `tcs.retention.window` на стороне query (ваше отклонение A-09 закрепило это); нормализовать `BusinessOperationProperties` null → empty для keys/description, чтобы сбои A-11 содержали validation message, а не NPE (ваше собственное follow-up).
- **Coverage gate**: добавить тот же execution `jacoco:check` (line 0.85 / branch 0.75, фаза verify) в `tc-query-api/pom.xml`, как в tc-persistence.
- **Документы**: если любой реализованный контракт отличается от 03 §4, записать примечание «Отклонение (фаза 3)» в документ и перечислить в отчёте.

## Контракты

- Ваши красные тесты A-08…A-12 — контракт; не ослаблять assertions для прохождения; если тест противоречит 03/05, вместо этого сообщить.
- `agent/design-v2/03-low-level-design.md` §4, `05-domain-model.md` §4 (`OperationLinker`, `WalkLimits`).

## Правила

- `CONVENTIONS.md`, `CLAUDE.md` (русские Javadoc/comments, самодостаточные). `mvn spotless:apply`.
- Проверка: `cd tcs-v2 && mvn verify -pl tc-query-api -am` зелёный, включая новый coverage gate. Другой агент параллельно работает в tc-ingester — не трогать его, и если сборка падает внутри исходников tc-ingester, перезапустить; сообщать постоянное вмешательство вместо исправления их модуля.

## Отчёт

Записать `agent/orchestration/reports/3d-qry.md` по шаблону, вернуть дословно. Включить показатели coverage. Ограничение: ~50 строк.
