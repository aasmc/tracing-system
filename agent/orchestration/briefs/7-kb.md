# Задание 7-kb — полное обновление базы знаний по demo и Compose

После ACCEPT фазы 7-0 обновить только `docs/knowledge-base/index.html` согласно проектному навыку и фактическому коду/отчётам.

## Содержимое

- Обзор: полное live demo и реальный пользовательский путь через внешний Keycloak UI теперь работают; будущими остаются только пункты compatibility/retention/failover/benchmark/deployment.
- Добавить отдельный раздел demo ровно с тремя сервисами и анимированными потоками T1/T2/T3: IdP → account → audit, IdP → audit; реальный starter/W3C propagation, типизированные/searchable annotations, корреляция session/code-hash, атомарная привязка second factor/client и отсутствие секретов.
- Добавить полную топологию Compose: PostgreSQL roles/migrator, Kafka topics/DLQ, ingester, query-api, Keycloak, все три бизнес-сервиса, UI, generator и verifier. Показать health/dependency gates и точки входа только на loopback.
- Объяснить сценарии/границы stdlib business-load generator и live UI journey: реальный вход Keycloak, поиск, три timeline bars, traces/drawer, неиндексируемый otp.attempt. Не утверждать наличие MSW.
- Зафиксировать итоговые принятые доказательства: три холодных запуска, по 300/300 операций в каждом, DLQ continuation, PostgreSQL recovery/no duplicates, unions 769/771/769 с нулём совпадений секретов, стабильные source trees, demo 27/27, generator 17/17, verifier 14/14, TCS 365 tests, UI 37+6, Lighthouse 100/100/100. Ясно отличить это от будущего profile-M benchmark.
- Сослаться на корневой `README.md` как полное руководство по запуску и на SHA вложенного demo `62332b809729d8731dd8bdc41658a2df7309fe07`. Placeholder в footer `PHASE7_COMMIT` предназначен оркестратору для замены на hash корневого code commit.

Сохранить русский однофайловый дизайн, автономные visible-only loops, скрытую pause, reduced motion и responsive accessibility. Проверить реальный Chromium desktop/mobile, все anchors/flows, ноль JS errors/overflow. Не изменять другие файлы, не создавать коммит и не начинать фазы 7-1…7-6.
