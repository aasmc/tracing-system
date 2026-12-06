# Независимое read-only ревью A7 — финальное повторное ревью

**Вердикт: APPROVE.**  
Base: `6577330`. Все три находки предыдущего ревью и A7-OPS-01 закрыты; открытых findings не осталось.

## Закрытие findings

### 1. MEDIUM — failed widgets metadata и потеря drill-down criteria — исправлено

- `tcs-v2/tc-ui/src/pages/AnalyticsPage.tsx:100-105` передаёт `metadataReady` только при успешном widgets query и наличии записи с нужным ID.
- `tcs-v2/tc-ui/src/components/AnalyticsWidgetCard.tsx:23-24,36-38` больше не выдаёт неизвестные фильтры за «Все значения»: выводится явное «Фильтры неизвестны».
- Scalar и grouped drill-down рендерятся только при известных метаданных (`AnalyticsWidgetCard.tsx:52-54,74-80`), поэтому ссылка без исходных `attr.*` больше не доступна.
- Ручное обновление повторяет failed widgets request вместе с analytics (`AnalyticsPage.tsx:58-65`). После успеха используются фактические criteria из recovered metadata.
- Регрессия `tcs-v2/tc-ui/src/test/unit/a07-analytics.test.tsx:91-135` проверяет failed widgets + successful analytics, отсутствие scalar/group links, сохранение последних данных при последующем analytics failure и восстановление точного `attr.auth.factor=SMS` после reload.

### 2. LOW — рекомендация для analytics 503 — исправлено

`AnalyticsPage.tsx:84-90` сохраняет общий `ErrorNotice` и неразрушающее last-data предупреждение, а для `ApiError` 503 дополнительно показывает «Сузьте период, добавьте критерий или уберите группировку». Это соответствует плану 7.3 и не меняет существующий search/trace `ErrorNotice`. Первичная 503 ветка покрыта `a07-analytics.test.tsx:137-144`; transient last-data ветка остаётся покрытой `a07-analytics.test.tsx:76-89`.

### 3. LOW — generated client в отчёте — исправлено

`agent/orchestration/reports/A7.md:10` теперь корректно указывает, что `src/api/generated/` намеренно Git-ignored и воспроизводимо создаётся из canonical YAML через generate/pretypecheck/prebuild. Это соответствует `tcs-v2/tc-ui/.gitignore:10` и `tcs-v2/tc-ui/package.json:8-12`; прежнего утверждения о checked-in файле больше нет.

### 4. A7-OPS-01 — OPERATIONS без конкретного definition — исправлено

- Форма предлагает явный option `Все определения` с пустым value (`tcs-v2/tc-ui/src/components/WidgetSettings.tsx:73-75`) и не требует выбора конкретного definition перед submit.
- Create и update сериализуют отсутствие ограничения как `definitionName: null`; для TRACES поле также остаётся null (`WidgetSettings.tsx:57-65`). Update по-прежнему добавляет optimistic `version` (`WidgetSettings.tsx:32-35`).
- MSW create не повторяет прежнее ошибочное требование definition (`tcs-v2/tc-ui/src/test/msw/analytics.ts:168-185`), а update сохраняет переданный null и проверяет version (`analytics.ts:188-206`).
- Create-регрессия перехватывает реальное request body и проверяет `metricType: OPERATIONS`, `definitionName: null` (`tcs-v2/tc-ui/src/test/unit/a07-settings.test.tsx:112-138`). Edit-регрессия переводит существующий `idp.login` в «Все определения» и проверяет `definitionName: null` вместе с `version: 1` (`a07-settings.test.tsx:140-165`). Обе проверки используют реальные form controls и openapi-fetch/MSW, а не только чтение состояния компонента.

## Подтверждение отсутствия регрессий

При повторном просмотре сохранены initial options/widgets/analytics requests, options-driven/default/URL windows, 15s refresh без overlap, focus/manual-refresh поведение, last-data rendering, scalar/group/20-group cap, CRUD request bodies и optimistic 409, admin scope/reader denial/returnTo, маршруты, responsive/accessibility и прежние search/trace/waterfall/auth регрессии. Dead A8 destinations не добавлены.

## Проверки

Проведён read-only просмотр исправленного implementation, MSW и unit-регрессий, включая A7-OPS-01 create/edit; `git diff --check 6577330` завершился без ошибок. Заявленные 58 unit / 8 Chromium / a11y 100 / production build приняты как результаты исполнителя и не перезапускались. Implementation и backend не изменялись; обновлён только этот отчёт.
