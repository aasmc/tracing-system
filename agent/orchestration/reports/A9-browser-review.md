# Независимое read-only ревью A9-demo browser/live evidence — финальное повторное ревью

**Вердикт: APPROVE.**  
Base/HEAD: `3a251fb1c8b1b112b1d36607106ebd4ab1d54a54`. Оба предыдущих LOW закрыты; открытых findings не осталось.

## 1. Browser errorsOnly изолирован от rule filter — исправлено

`opentelemetry-demo/ui-e2e/analytics-journey.spec.ts:81-115` теперь:

- отдельно проверяет success/error rule filters, затем возвращает `Все правила`;
- при необходимости проходит bounded keyset-страницы до одновременного presence success/error; отсутствие кнопки/данных или исчерпание страниц приведёт к failure, а не к false pass;
- ожидает реальный `/api/v2/important-traces` response с `errorsOnly=true` и **без** `ruleId`;
- проверяет HTTP 200, отсутствие success ID и presence error ID непосредственно в response body;
- только затем проверяет checkbox/URL и UI absence/presence.

Это устраняет прежнюю зависимость от error-rule и одновременно доказывает browser serialization и реальную API фильтрацию.

Новый evidence `/tmp/tcs-a9-analytics-review-1796565116-51160/run.json` имеет `status=PASS`, `browser.status=PASS`, `exact_counts.errors_only=true` и `sql_matches=true`. `analytics-playwright.json` содержит 3 passed, 0 unexpected/skipped/flaky. Screenshot `admin-analytics.png` показывает populated cards и новый nonzero runtime widget; important journey по-прежнему проверяет waterfall/expiry и three-bar timeline.

## 2. Expired-list absence имеет readiness и response guard — исправлено

`opentelemetry-demo/ui-e2e/retention-journey.spec.ts:9-26` теперь:

- устанавливает `waitForResponse` до перехода `/important`;
- ждёт именно `/api/v2/important-traces`, требует HTTP 200 и отсутствие trace ID в response body;
- ждёт исчезновения loading, явный `Важные трейсы не найдены`, отсутствие alert и только затем отсутствие ссылки;
- отдельно сохраняет direct detail проверку `TRACE_NOT_FOUND` / HTTP 404.

Новый `/tmp/tcs-a9-retention-review-1796565396-53372/result.json` имеет `status=PASS`: ordinary 404 после ordinary expiry, important 200 после ordinary expiry, partial operation, important 404 после PT7M и browser before/after. `timeline.jsonl` подтверждает порядок survived → expiry → cleanup → expired browser. Оба Playwright JSON содержат по одному passed без retries/flaky. Новый `retention-expired.png` визуально показывает настоящий TRACE_NOT_FOUND/404 для того же trace ID. Оба cleanup.txt содержат 0 containers/volumes/networks.

## Итоговая оценка live evidence

Real Keycloak остаётся немокнутым: specs используют форму `#username/#password/#kc-login` и реальный `.account`, без MSW, route interception или stored-token injection. Admin/reader, analytics windows/runtime widget, important success/error, waterfall/timeline и shortened real-wall-clock retention подтверждены фактическими API/UI checks. `workers=1`, `retries=0`; новые bounded pagination/readiness условия завершаются failure при отсутствии ожидаемых данных.

Production-дефектов из предоставленной evidence не выявлено. Прежние замечания были test-only и теперь закрыты без ослабления assertions.

## Проверки ревью

Read-only просмотр исправленных specs, новых run/result/timeline/Playwright JSON и screenshots; `git diff --check 3a251fb` завершился без ошибок. Live suites и builds не повторялись. Implementation не изменялся; обновлён только этот отчёт.
