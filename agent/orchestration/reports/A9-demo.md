# A9-demo — DONE

Реализованы и проверены demo settings, живой запуск, generalized analytics/important journeys и изолированный shortened-retention E2E. Бизнес-сервисы и production Java не изменялись; специальной классификации в них нет. README/KB и плановые checkbox не обновлялись, commit не создавался. Отдельно закоммиченный SchedulerIT fix в HEAD `3a251fb1c8b1b112b1d36607106ebd4ab1d54a54` не дублировался.

## Реализация

- `demo-settings-init` получает настоящий `admin` Keycloak JWT со scope `openid profile tcs.read tcs.admin`, bounded-ожидает indexed keys и `idp.login`, затем использует только admin API. Пять виджетов используют общие `TRACES`/`OPERATIONS`, criteria/groupBy/definitionName; два PT24H правила используют `user_id=user-000` и `exception=BadGateway`. Повтор по имени сохраняет IDs, ничего не создаёт и не вызывает version conflict.
- `start-demo.sh` запускает базовый стек и генератор, создаёт реальный downstream 502 с временной остановкой/восстановлением audit, запускает settings job и bounded `demo-readiness`. После успеха генератор продолжает работать. Сохранены `.env.local` и безопасный повторный запуск без `down`; печатаются demo/admin, `/`, `/important`, `/settings` и direct trace/operation guidance.
- Keycloak init идемпотентно создаёт `tcs-reader`/`tcs-admin`; dynamic и стандартные localhost callback/web origins поддерживаются вместе.
- Verifier получил real-API команды для readiness, analytics, custom workflows, error probe, important rule/search, trace detail и operation view. Network diagnostics не содержат credentials/query secrets.
- Изолированные runners используют собственные Compose project names, случайные пароли, динамические loopback ports и traps, которые удаляют только собственные containers/volumes/networks.

## Файлы

- `docker-compose.yml`, `start-demo.sh`, `deploy/docker/settings-init.Dockerfile`, `deploy/keycloak/init-users.sh`.
- `deploy/demo/settings-init/settings_init.py`, `deploy/demo/settings-init/test_settings_init.py`.
- `deploy/demo/verify/verifier.py`, `live_smoke.py`, `test_a9_contract.py`, `test_compose_contract.py`, `test_live_evidence.py`.
- `deploy/demo/analytics/docker-compose.analytics.yml`, `analytics_demo.py`, `run-analytics.sh`.
- `deploy/demo/retention/retention_drill.py`, `docker-compose.important-retention.yml`, `important_retention.py`, `run-important-retention.sh`.
- `opentelemetry-demo/ui-e2e/playwright.config.ts`, `analytics-journey.spec.ts`, `retention-journey.spec.ts`.
- `agent/orchestration/reports/A9-demo.md`.

## Автоматические проверки

- `cd tcs-v2 && mvn verify` на финальном HEAD: **BUILD SUCCESS**, все 9 reactor modules, coverage checks passed; 2:47 min. Лог: `/tmp/tcs-a9-mvn-verify-final.log`.
- Python discovery в `deploy/demo/verify`, `settings-init`, `load-generator`: **21 + 2 + 17 = 40 tests passed**.
- `cd tcs-v2/tc-ui && npm test`: **11/11 files, 71/71 tests passed**; `npm run typecheck` и `npm run build` успешны, 119 модулей.
- `bash -n` для start/Keycloak/isolated runners, `py_compile` для изменённого Python и `git diff --check`: успешно.
- `cd opentelemetry-demo/ui-e2e && npx playwright test --list`: **5 tests в 3 files**. Live evidence ниже относится к реальным Keycloak/API/Chromium, не к MSW.

## Финальный interactive `./start-demo.sh`

Команда завершилась с кодом **0**, readiness `status=PASS`:

- `trace_count=13004`
- `bookstore_trace_count=10759`
- `all_operation_count=3520`
- `idp_operation_count=3521`
- `important_total=2172`
- `important_errors=342`
- `dataAsOf=2026-12-06T13:12:22.218803635Z`

Лог: `/tmp/tcs-a9-start-demo-final.log`. Эти значения сняты во время продолжающейся нагрузки; строгое API/SQL равенство отдельно проверено ниже на isolated стеке после остановки его генератора. Все 10 long-running default containers `tracing-system` остаются healthy; `load-generator` имеет `Running=true`, `health=healthy` и продолжает печатать новые `operation_finished` после завершения A9. Default project/data не удалялись.

## Isolated analytics/API/browser — PASS

Команда: `deploy/demo/analytics/run-analytics.sh /tmp/tcs-a9-analytics-review-1796565116-51160`.

- Evidence: `/tmp/tcs-a9-analytics-review-1796565116-51160/run.json`; SHA-256 evidence set: `400f30569459ec23b306047663e86f41bf7a4c790606a9a5399731deffbb6356`; `post_run_content_equivalent=true`.
- Initial readiness: traces **265**, bookstore **37**, all operations **13**, idp.login **13**, important total/errors **183/180**.
- После двух дополнительных трёхтрейсовых workflows API и SQL совпали точно: traces **284**, bookstore **48**, all operations **15**, idp.login **15** (`sql_matches=true`).
- Important stats после workflows: total/errors **186/180**; successful-rule filter и `errorsOnly` проверены. Реальный error probe вернул **502**; demo widget mutation вернул **403**; direct `PT2H` вернул **400 ANALYTICS_WINDOW_TOO_LARGE**.
- Runtime widget создан без rebuild, все бизнес-поля/version совпали между POST и GET. Timestamp сравниваются с точным PostgreSQL microsecond rounding; unit regressions покрывают округление nanoseconds и отклоняют реальную разницу в 1 мкс.
- Повтор settings init: `created=[]` для пяти виджетов и двух правил, IDs неизменны.
- Chromium: **3/3 passed** за 19.9 s — admin windows/runtime widget/refresh, demo admin denial, important success/error + waterfall/expiry + three-trace operation timeline. После error-rule journey возвращает **Все правила**, при необходимости загружает bounded keyset pages и ждёт success+error. Затем получен реальный **200** `/api/v2/important-traces?errorsOnly=true` **без `ruleId`**: response body не содержит success и содержит error; UI также скрывает success и показывает error. Это закрывает LOW из `A9-browser-review.md`. См. `analytics-playwright.json` и `15-browser.stdout`.
- Cleanup: `containers=0`, `volumes=0`, `networks=0` (`cleanup.txt`).

## Isolated shortened important retention — PASS

Команда: `deploy/demo/retention/run-important-retention.sh /tmp/tcs-a9-retention-review-1796565396-53372`.

- Ordinary window **5m**, partition width **1m**, maintenance **5s**. Custom general rule: `auth.factor=SMS AND client_id=retention-client`, retention **PT7M**; `ordinary-client` ему не соответствует.
- Использован **реальный wall clock без synthetic timestamp/clock offset**. Important `first_received_at=2026-12-06 13:58:56.061+00`, `expires_at=2026-12-06 14:05:56.061+00`.
- Ordinary trace после ordinary expiry: API **404**. Important trace после этого: API **200**, searchable/readable, operation `partial=true` с одним surviving member; real Keycloak/Chromium до expiry passed за 1.6 s.
- Сразу после important expiry дождались API **404**. Асинхронная очистка изменила registry/spans/attributes/matches/resources с `1|5|19|1|3` на **`0|0|0|0|0`** за bounded poll; событие зафиксировано в `2026-12-06T14:06:03.007776+00`.
- Expired Chromium journey дождался реального **200** `/api/v2/important-traces`, проверил отсутствие trace в response body, отсутствие loading/error и видимый empty-state **Важные трейсы не найдены**; только затем проверил отсутствие ссылки. Direct trace сохраняет `TRACE_NOT_FOUND` / **HTTP 404**. Это закрывает второй LOW из `A9-browser-review.md`; expired browser passed за 1.4 s.
- Evidence: `/tmp/tcs-a9-retention-review-1796565396-53372/result.json`, `timeline.jsonl`, `playwright-survived.json`, `playwright-expired.json`, `082-browser-survived.stdout`, `087-browser-expired.stdout`; итог `status=PASS`.
- Cleanup: `containers=0`, `volumes=0`, `networks=0` (`cleanup.txt`).

Финальный глобальный sweep по `tcs-a9-*`: **0 containers / 0 volumes / 0 networks**. Активных A9 background tasks не осталось. Блокеров и невыполненных проверок нет.
