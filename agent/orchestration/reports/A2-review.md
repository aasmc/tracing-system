# Независимое ревью A2 — APPROVE

Повторно проверены исправления двух findings предыдущего ревью в фактических implementation-файлах и тестах. Оба finding устранены; новых замечаний в проверенном объёме нет. Implementation не изменялся.

## 1. MAJOR про OpenAPI success statuses — устранён

- `AnalyticsSettingsController.java:43-64` и `ImportantRuleSettingsController.java:36-57` теперь имеют `@ResponseStatus(CREATED)` на POST и `@ResponseStatus(NO_CONTENT)` на DELETE. Это соответствует уже существующим `ResponseEntity.created(...)` и `ResponseEntity.noContent()`.
- Canonical OpenAPI теперь объявляет:
  - DELETE important rule — `204`: `tc-query-api.openapi.yaml:80-81`;
  - DELETE widget — `204`: `:175-176`;
  - POST important rule — `201`: `:227-232`;
  - POST widget — `201`: `:271-276`.
- `OpenApiIT.java:120-170` проверяет 201 для обоих POST, 204 для обоих DELETE, отсутствие ошибочного 200 и отсутствие content у 204. Byte parity runtime/canonical сохранён отдельным тестом `OpenApiIT.java:39-47`.

Таким образом generated contract теперь совпадает с фактическими HTTP responses, а parity больше не маскирует расхождение.

## 2. MINOR про type mismatch — устранён

- Settings controllers принимают `{id}` как `String` и вызывают локальный `SettingsIds.parse`; `@Parameter(schema = @Schema(... format = "uuid"))` сохраняет UUID-схему OpenAPI.
- `SettingsIds.java:10-16` переводит только ошибку разбора settings UUID в `QueryViolationException(INVALID_SETTINGS_ID)` с сохранённой причиной.
- `QueryApiExceptionHandler.java:19-40` возвращает generic `INVALID_REQUEST_PARAMETER` для остальных `MethodArgumentTypeMismatchException`; прежние mappings 400/404/409, domain violations и timeout не изменены.
- `QueryErrorCode.java:20-24` различает generic request parameter и settings UUID.
- Регрессии покрыты:
  - malformed search `limit` → `INVALID_REQUEST_PARAMETER`, не `INVALID_SETTINGS_ID`: `ProblemDetailIT.java:78-85`;
  - malformed DELETE `version` → `INVALID_REQUEST_PARAMETER`, не `INVALID_SETTINGS_ID`: `SettingsControllerIT.java:223-234`;
  - invalid settings UUID по-прежнему → `INVALID_SETTINGS_ID`: `SettingsControllerIT.java:206-220`;
  - прежние коды `INVALID_TRACE_ID`, `INVALID_SPAN_ID`, `NO_CRITERIA`, `TOO_MANY_CRITERIA`, `INVALID_TIME_RANGE`, `INVALID_CURSOR`, `KEY_NOT_IN_DEFINITION`, 404 и `QUERY_TIMEOUT` остаются в `ProblemDetailIT.java:53-75,87-106`.

## Фактические проверки повторного ревью

Выполнен только целевой набор query-api IT:

```bash
mvn -pl tc-query-api -am \
  -Dit.test=OpenApiIT,SettingsControllerIT,ProblemDetailIT \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dfailsafe.failIfNoSpecifiedTests=false verify
```

Результат: **BUILD SUCCESS**; целевые `OpenApiIT` — 5, `SettingsControllerIT` — 6, `ProblemDetailIT` — 3; всего 14 целевых IT, 0 failures/errors/skips. Это независимо подтверждает canonical/runtime parity, реальные 201/204 и прежние/новые error mappings.

`git diff --check 6badfaa` также успешен. Сообщённый исполнителем полный verify (**SUCCESS**, query-api 95 IT) согласуется с двумя добавленными regression tests. Полный suite и Compose suite в повторном ревью не перезапускались; ранее фактически проверенный Compose contract имел результат 10/10.
