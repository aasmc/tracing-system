# Независимое ревью A9-demo infrastructure — APPROVE

База: `3a251fb`. Проверены фактический diff, shell/Python implementation, verifier, isolated Compose profiles и указанные evidence JSON/JSONL, а не только итоговый отчёт. Открытых замечаний нет. Implementation не изменялось.

## Settings-init

- `settings_init.py:124-139` получает реальный admin JWT через `verifier.keycloak_token(..., scope="openid profile tcs.read tcs.admin")`; пароль берётся из существующего `ADMIN_USER_PASSWORD`, результат не печатает credentials.
- `settings_init.py:73-89` имеет bounded prerequisite wait (180s по умолчанию), проверяет indexed `client_id/user_id/exception` и `idp.login` через read API. HTTP timeout остаётся ограниченным verifier'ом.
- `settings_init.py:92-121` идентифицирует seed settings по имени, повторно использует IDs и ничего не создаёт повторно; error/conflict paths завершаются ненулевым кодом. Пять widgets и два правила в `:9-70` соответствуют требуемым generalized metrics/criteria/definition/group и PT24H, без SQL bypass.
- `test_settings_init.py:14-52` подтверждает сохранение IDs, отсутствие duplicates/version increments при повторе.

## Compose и start-demo

- `demo-settings-init` в `docker-compose.yml` зависит от успешного `keycloak-init`, healthy query/IdP и запущенного generator; job имеет `restart: "no"`, resource limits и только backend network. Credentials проходят через существующий env wiring.
- `start-demo.sh:43-96,135-166` проверяет exit codes одноразовых jobs, health долгоживущих services и ограничивает settings/projection/readiness ожидание. Generator продолжает работать после успеха.
- Error probe в `start-demo.sh:111-133` восстанавливает audit и проверяет его health. Скрипт не выполняет `down`/удаление volumes на default project; `.env.local` остаётся поддержанным. Повторный `up` не разрушает данные и позволяет idempotent settings job выполниться снова.
- Keycloak init создаёт roles идемпотентно, а redirect/web origins содержат как dynamic isolated UI URL, так и стандартный localhost callback.

## Verifier и фактические API/SQL semantics

- `verifier.py` использует реальный PKCE/Keycloak flow, bounded HTTP bodies/timeouts и не выводит токены/query secrets в diagnostics.
- `demo_readiness` требует всех пяти seed widgets, ненулевых traces/operations и success+error important stats.
- `demo_analytics` проверяет presets/from/to, above-max 400, admin create без rebuild, demo 403, совпадение runtime widget полей и timestamps с PostgreSQL microsecond rounding, important rule/success/errorsOnly responses.
- `analytics_demo.py:59-83` независимо сравнивает API counts с SQL `operation_instance` и `span/trace_attribute` за фактический response `from/to`; evidence `run.json` содержит `sql_matches=true` и согласованные counts 286/51/16/16. Browser evidence фиксирует реальные admin windows/runtime refresh, demo denial и important waterfall/timeline.

## Shortened-retention evidence

`important_retention.py:43-96` использует реальный wall clock и общий rule `auth.factor=SMS AND client_id=retention-client`, без production backdoor:

- проверяет initial readability и `expires_at = first_received_at + 7m`;
- ждёт фактического ordinary 404 и проверяет нулевые ordinary rows;
- после этого подтверждает important 200, authoritative badge/expiry, search и operation `partial=true` с одним surviving member;
- ждёт назначенного expiry, получает important 404 и проверяет исчезновение из search и всех зависимых таблиц.

`result.json` и `timeline.jsonl` хронологически согласованы: ordinary expiry предшествует `11:21:14.735+00`, cleanup зарегистрирован после него с counts `0|0|0|0|0`; оба Chromium прохода отмечены как real Keycloak. Evidence не выглядит как UI mock или раннее удаление.

## Cleanup/isolation

Оба runners создают собственные Compose project names, случайные пароли и loopback ports. EXIT traps выполняют `down -v --remove-orphans` только с собственными files/project, а итоговые counts вычисляются по `com.docker.compose.project` label. Default project/data этими runners не затрагиваются; interactive stack по отчёту остаётся запущенным.

## Фактические проверки ревью

- `bash -n` для start/Keycloak/обоих isolated runners — успешно.
- `python3 -B deploy/demo/settings-init/test_settings_init.py` — **2/2 passed**.
- `git diff --check 3a251fb` — успешно.

Длительные Maven/UI/live проверки не повторялись. Предоставленные 40 Python tests, full backend verify и live PASS согласуются с фактическим кодом и evidence.
