# Финальная приёмка функционального демо — 2026-12-05

## Вердикт

**ACCEPT.** Текущий функциональный объём принят независимой read-only приёмкой после успешного frozen-tree live-прогона. Расхождений и блокеров в заявленном объёме не найдено.

Failover, production setup, profile-M benchmarks, Helm/Grafana и production runbook исключены пользователем из текущего объёма. Они не считаются выполненными и не влияют на этот вердикт.

## Зафиксированные ревизии

- Root во время live-прогона: `0cc678e67eb69c72ae71e76483c62d63983cba30`.
- Nested demo: `a556f9bb2e2809a2c950c2cd1a55cacfec8a7867`.
- Root source-tree SHA-256 в начале и конце: `32f46489febee388c33fca1152c99c31f040c9d0d7bfa042fe1a28a29c0941ca`.
- Demo source-tree SHA-256 в начале и конце: `2265793fff5828ccc7db460205e76d3a232c0581a73ba9533a55895610ed4cac`.
- `post_run_content_equivalent=true`; оба git-дерева после прогона чистые.

## Сборки и независимые проверки

- `cd tcs-v2 && mvn verify` — **BUILD SUCCESS, 366 тестов**, ноль failures/errors/skips; Spotless и JaCoCo зелёные. Журнал: `/tmp/tcs-v2-functional-final-verify.log`.
- `cd opentelemetry-demo && ./mvnw verify` — **28/28 тестов**, включая настоящий `IdpLoginE2EIT` с пятью Spring Boot-контекстами, Testcontainers Kafka/PostgreSQL и JWT.
- Изолированный `clean package -DskipTests` с отдельным Maven-репозиторием — успешен.
- `docker build --no-cache` IdP — успешен. Независимое повторное ревью Phase 7-1 — **APPROVE**.
- Настоящий OpenTelemetry Collector Contrib 0.166.0 декодирует уникальную текущую запись starter. Повторная приёмка Phase 7-2 — **ACCEPT**.
- Retention drill `/tmp/tcs-retention-drill-review-fixed/` — **PASS**: наличие строк до границы, отсутствие раннего drop, физическое удаление старой партиции, точные 13/34/6 у свежих операций, чистые логи и cleanup. Повторная приёмка Phase 7-3 — **ACCEPT**.
- База знаний содержит 15 автономных динамических диаграмм; проверены Chromium desktop/mobile, автозапуск и повторение, anchors, reduced-motion, отсутствие overflow и JavaScript-ошибок.

## Frozen-tree live-прогон

Команда:

```bash
deploy/demo/verify/run-live.sh /tmp/tcs-live-functional-final-clean
```

Итог:

- wrapper: **PASS**;
- evidence: `/tmp/tcs-live-functional-final-clean/`, 88 файлов;
- evidence SHA-256: `dc8c5a89f739f638f098413bfd8aad76cfa6ca9948968e5b36f642cb4893dd9e`;
- `run.json` SHA-256: `18412adb6b477f887ded0ad305fb5befe16dc8794cdce6d98a2c61917a655571`;
- **L-08 PASS** — ровно три распределённых трейса, ожидаемые сервисы, связывание и атрибуты, JWT/CORS 200/401/403;
- **L-09 PASS** — настоящий Keycloak + Chromium/Playwright, три полосы операции, трейсы и deep-linked span, ноль ошибок браузера;
- **L-10 PASS** — повреждённая запись попала в настоящий DLQ с исходными key/value и `UNDECODABLE`, метрика выросла 0 → 1, последующий приём успешен;
- **L-11 PASS** — PostgreSQL pause дал lag 3; после unpause найдены три трейса, 13 строк и 13 уникальных span identities, lag снова 0;
- **L-12 PASS** — 300/300 операций, 0 ошибок, 306,186 секунды нагрузки, lag max/final 17/0;
- объединение 769 отпечатков секретов; 3 979 токенов журналов и 51 298 текстовых значений PostgreSQL, ноль совпадений, ноль секретных атрибутов и некорректных хешей кода;
- все девять долгоживущих сервисов healthy, ноль перезапусков/OOM;
- cleanup выполнен только для изолированного Compose-проекта.

Это полноценный функциональный smoke полного стека, а не benchmark производственной ёмкости.

## Исключённый прогон

`/tmp/tcs-live-functional-final` не используется как accepted evidence. Его функциональные проверки L-08…L-12 фактически были PASS, но во время выполнения параллельно редактировались документация и база знаний. Provenance-гейт правильно обнаружил изменение root source hash и вернул FAIL. Чистый повторный прогон выше устранил именно ошибку процесса без изменения production verifier.
