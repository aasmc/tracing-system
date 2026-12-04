# Задание 7-live — live Compose verifier и реальный UI E2E фазы 7-0

## Предусловия

Фаза 6 принята; demo a+b, infrastructure L-07 и generator L-06 завершены. L-01…L-05 могут выполняться параллельно как test-only packet: не изменять его Java test files. Перебазировать работу на фактические files/contracts. Никакие MSW, TestJwtIssuer, MockMvc или component fakes не допускаются как live-доказательство.

## Требуемая реализация/проверки

1. `deploy/demo/verify/`: stdlib Python live verifier + shell orchestration с ограниченным polling и cleanup traps. `opentelemetry-demo/ui-e2e/`: закреплённая конфигурация Playwright для реального браузера и путь через реальные Keycloak/UI/API. Любое исправление Compose должно сохранять L-07.
2. Холодный запуск с `down -v --remove-orphans`; собрать/запустить все images; каждый long-running service healthy и каждый bootstrap/migrator job завершается с exit 0. Зафиксировать image/container health и доказательства запуска.
3. **L-08:** выполнить известный полный бизнес-процесс и запросить `idp.login` по session; ровно три трассы с ожидаемыми service names, timeline/linking values, hashed code и searchable/non-indexed attributes. API token получен из реального Keycloak.
4. **L-09:** реальный путь Chromium: вход в Keycloak как demo, attribute search, три operation bars, открытие T1/T2/T3, deep-linked span drawer, `otp.attempt` виден в деталях, но отсутствует в indexed keys; никаких browser/JS errors. Также пути noaccess 403 и missing/invalid token 401 API.
5. **L-10:** отправить уникальные invalid protobuf bytes в `otlp-traces`; проверить реальные DLQ original key/value + UNDECODABLE/source headers, рост dead_letter metric, затем успешность ещё одного полного login.
6. **L-11:** приостановить PostgreSQL с host (никогда не монтировать Docker socket); доказать consumer lag/отсутствие новой видимой операции; всегда возобновлять через trap; recovery даёт ровно три трассы без duplicate span identities/offset loss.
7. **L-12:** CORS positive/negative, secret scan logs/attributes, пятиминутный finite business-load run с ограниченным lag, возвращающимся к baseline, и без OOM/restart. Явно не profile-M benchmark.
8. Записать машинно- и человекочитаемые smoke evidence вне git/ignored; удалить только ресурсы, созданные проверкой. Выполнить полный чистый live smoke три раза подряд без flakes; любое изменение кода аннулирует предыдущие запуски.

## Отчёт

Записать `agent/orchestration/reports/7-live.md` с точными командами, доказательствами по каждому L, startup/health, hashes/results трёх запусков и нерешёнными ограничениями. Вернуть дословно. Никакого самоутверждения independent review, README/KB/commit или реализации существующих 7-1…7-6.
